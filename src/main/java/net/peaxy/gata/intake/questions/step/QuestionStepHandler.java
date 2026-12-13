package net.peaxy.gata.intake.questions.step;

import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.llm.LlmException;
import net.peaxy.gata.intake.questions.QuestionGenerator;
import net.peaxy.gata.intake.questions.QuestionPrompt;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService.Resolved;
import net.peaxy.gata.intake.questions.step.QuestionPlan.Candidate;
import net.peaxy.gata.intake.questions.step.QuestionRepository.RunInfo;
import net.peaxy.gata.intake.questions.step.QuestionRepository.Totals;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Step 60: write the questions each chunk of the run answers, for the project's audience.
 *
 * <ol>
 * <li><b>Settings.</b> How many questions and for which chunks come from the extraction profile
 *     the run recorded (step 27 or 30). {@code perChunk: 0} deletes the run's sets and their
 *     vectors and finishes: the step stays in every step list, and turning questions on or off is
 *     a profile change.</li>
 * <li><b>Audience.</b> The run records its question profile on its first execution and keeps it
 *     through retries and FAILED refreshes, so one document is written for one audience. A STALE
 *     or ALL refresh takes the project's current profile: selecting another profile and refreshing
 *     from step 60 is how a run changes audience.</li>
 * <li><b>Plan.</b> {@link QuestionPlan} decides which sets to delete, trim, and make.</li>
 * <li><b>Reuse.</b> A chunk whose text, model, and prompt version match a chunk of an earlier run
 *     of the document gets a copy of its set: a re-run of an unchanged document calls no model.</li>
 * <li><b>Generate.</b> The rest, on virtual threads; the generator's semaphore keeps the chat
 *     server's load at {@code gata.questions.max-concurrent-calls}. Each set is stored as it
 *     returns, so a step stopped part way keeps what it finished.</li>
 * </ol>
 *
 * <p><b>Errors.</b> A chat server that is down stops the step with Retry; finished sets stay. An
 * unusable answer for one chunk is stored as a FAILED set and the step continues: the chunk is
 * still found by its content, and the next attempt or refresh tries it again. A run without a
 * recorded extraction profile fails, because step 30 records one before any chunk exists.
 */
@Component
public class QuestionStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(QuestionStepHandler.class);

    static final int STEP_ID = 60;

    private final QuestionRepository repository;
    private final ExtractionProfileService extractionProfiles;
    private final QuestionProfileService questionProfiles;
    private final QuestionGenerator generator;
    private final RunRefreshRepository refreshes;
    private final TokenCounter tokens;
    private final StepProgress progress;

    public QuestionStepHandler(QuestionRepository repository, ExtractionProfileService extractionProfiles,
                               QuestionProfileService questionProfiles, QuestionGenerator generator,
                               RunRefreshRepository refreshes, TokenCounter tokens, StepProgress progress) {
        this.repository = repository;
        this.extractionProfiles = extractionProfiles;
        this.questionProfiles = questionProfiles;
        this.generator = generator;
        this.refreshes = refreshes;
        this.tokens = tokens;
        this.progress = progress;
    }

    @Override
    public int stepId() {
        return STEP_ID;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        long start = System.nanoTime();
        RunInfo run = repository.run(ctx.runId())
                .orElseThrow(() -> new IllegalStateException("Run " + ctx.runId() + " not found"));
        if (run.extractionProfileId() == null) {
            return StepResult.fail("The run has no recorded extraction profile; step 30 records it before writing"
                    + " chunks, so run the refresh from step 30");
        }
        ProfileRow extraction = extractionProfiles.row(run.extractionProfileId());
        ExtractionProfile.Questions settings = extractionProfiles.conventions(extraction).profile().questions();
        String extractionName = extraction.name() + " v" + extraction.version();

        if (!settings.enabled()) {
            int deleted = repository.deleteRunSets(ctx.runId());
            LOG.info("Run {}: questions are off in extraction profile {}; {} sets deleted", ctx.runId(),
                    extractionName, deleted);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("questions", "off");
            details.put("extractionProfile", extractionName);
            details.put("deletedSets", deleted);
            return StepResult.done(details);
        }

        Refresh refresh = refreshes.forRun(ctx.runId());
        Resolved audience = audience(ctx, run, refresh);
        String model = generator.model();
        String promptVersion = QuestionPrompt.version(audience.profile());

        List<Candidate> candidates = repository.chunks(ctx.runId()).stream()
                .map(c -> new Candidate(c.chunkId(), c.ordinal(), c.kind(), c.header(), c.text(), tokens.count(c.text())))
                .toList();
        QuestionPlan plan = QuestionPlan.of(candidates, repository.sets(ctx.runId()), settings, refresh, model,
                promptVersion);
        int perChunk = settings.perChunk();

        repository.deleteSets(plan.delete());
        repository.trim(plan.trim(), perChunk);
        List<UUID> reused = repository.copyReusable(ctx.runId(), plan.missing().stream().map(Candidate::chunkId).toList(),
                perChunk, model, promptVersion, audience.row().id());
        Set<UUID> reusedIds = new HashSet<>(reused);
        List<Candidate> todo = plan.missing().stream().filter(c -> !reusedIds.contains(c.chunkId())).toList();

        StepProgress.Tracker tracker = progress.start(ctx.runId(), STEP_ID, todo.size());
        Generation generation = new Generation();
        StepResult stopped = generateAll(ctx, todo, audience, perChunk, tracker, generation);
        if (stopped != null) {
            return stopped;
        }

        Totals totals = repository.totals(ctx.runId());
        QuestionPlan.Counts counts = plan.counts();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("extractionProfile", extractionName);
        details.put("questionProfile", audience.row().name() + " v" + audience.row().version());
        details.put("model", model);
        details.put("promptVersion", promptVersion);
        details.put("perChunk", perChunk);
        details.put("chunks", counts.chunks());
        details.put("selected", counts.selected());
        details.put("skippedKind", counts.skippedKind());
        details.put("skippedShort", counts.skippedShort());
        details.put("generated", generation.done.get());
        details.put("failed", generation.failed.get());
        details.put("reused", reused.size());
        details.put("kept", counts.kept());
        details.put("trimmed", counts.trimmed());
        details.put("redoneFailed", counts.failedRedone());
        details.put("redoneRefresh", counts.refreshRedone());
        details.put("redoneTooFew", counts.tooFewRedone());
        details.put("deletedUnselected", counts.unselectedDeleted());
        details.put("questions", totals.questions());
        details.put("setsFailed", totals.failed());
        details.put("outputTokens", generation.outputTokens.get());
        details.put("modelMs", generation.modelMs.get());
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        LOG.info("Run {}: questions for {} of {} chunks ({} generated, {} reused, {} kept, {} failed), {} questions, "
                        + "profile {}, {} per chunk", ctx.runId(), counts.selected(), counts.chunks(), generation.done.get(),
                reused.size(), counts.kept() + counts.trimmed(), generation.failed.get(), totals.questions(),
                details.get("questionProfile"), perChunk);
        return StepResult.done(details);
    }

    /**
     * The question profile of this execution: the recorded one, unless a STALE or ALL refresh asks
     * for the project's current one. A new choice is recorded on the run before any set is written.
     */
    private Resolved audience(RunContext ctx, RunInfo run, Refresh refresh) {
        boolean takeCurrent = refresh.mode() == Refresh.Mode.STALE || refresh.mode() == Refresh.Mode.ALL;
        if (run.questionProfileId() != null && !takeCurrent) {
            return questionProfiles.resolve(questionProfiles.row(run.questionProfileId()));
        }
        Resolved current = questionProfiles.forProject(run.projectId());
        if (!current.row().id().equals(run.questionProfileId())
                && !repository.setRunQuestionProfile(ctx.runId(), ctx.workerId(), current.row().id())) {
            throw new CancellationException("Lease lost");
        }
        return current;
    }

    /** Counters shared by the generating threads. */
    private static final class Generation {
        final AtomicLong done = new AtomicLong();
        final AtomicLong failed = new AtomicLong();
        final AtomicLong outputTokens = new AtomicLong();
        final AtomicLong modelMs = new AtomicLong();
    }

    /** @return null when every chunk has a stored set; otherwise the Retry that stops the step */
    private @Nullable StepResult generateAll(RunContext ctx, List<Candidate> todo, Resolved audience, int perChunk,
                                             StepProgress.Tracker tracker, Generation generation) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(todo.size());
            for (Candidate c : todo) {
                futures.add(pool.submit(() -> {
                    generateOne(ctx, c, audience, perChunk, tracker, generation);
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException ee) {
                    // Stop the remaining chunks; they would hit the same problem. Closing the pool
                    // interrupts them, and what already finished stays stored for the next attempt.
                    pool.shutdownNow();
                    return switch (ee.getCause()) {
                        case LlmException.Unavailable u -> StepResult.retry("Chat model unavailable: " + u.getMessage());
                        case CancellationException c -> throw c;
                        case RuntimeException r -> throw r;
                        case Throwable t -> StepResult.retry(t.toString());
                    };
                } catch (InterruptedException ie) {
                    pool.shutdownNow();
                    Thread.currentThread().interrupt();
                    throw new CancellationException("Interrupted while writing questions");
                }
            }
        }
        return null;
    }

    private void generateOne(RunContext ctx, Candidate c, Resolved audience, int perChunk,
                             StepProgress.Tracker tracker, Generation generation) {
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        QuestionGenerator.Outcome outcome = generator.generate(
                new QuestionGenerator.Input(c.header(), c.kind(), c.text()), audience.profile(), perChunk);
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        repository.store(ctx.runId(), c.chunkId(), audience.row().id(), perChunk, outcome);
        generation.modelMs.addAndGet(outcome.durationMs());
        String item = "chunk " + c.ordinal();
        switch (outcome) {
            case QuestionGenerator.Result r -> {
                generation.done.incrementAndGet();
                if (r.outputTokens() != null) {
                    generation.outputTokens.addAndGet(r.outputTokens());
                }
                tracker.done(item);
            }
            case QuestionGenerator.Failure f -> {
                generation.failed.incrementAndGet();
                if (f.outputTokens() != null) {
                    generation.outputTokens.addAndGet(f.outputTokens());
                }
                LOG.warn("Run {}: questions for chunk {} failed: {}", ctx.runId(), c.ordinal(), f.error());
                tracker.failed(item);
            }
        }
    }
}
