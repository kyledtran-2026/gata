package net.peaxy.gata.intake.questions.step;

import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import net.peaxy.gata.intake.questions.QuestionGenerator;
import net.peaxy.gata.intake.questions.QuestionPrompt;
import net.peaxy.gata.intake.questions.QuestionProperties;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService.Resolved;
import net.peaxy.gata.intake.questions.settings.ProjectQuestionSettingsRepository;
import net.peaxy.gata.intake.questions.settings.QuestionSettings;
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
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Step 60: write the questions each chunk of the run answers, for the project's audience.
 *
 * <ol>
 * <li><b>Settings.</b> How many questions each kind of chunk gets, which kinds, and the shortest
 *     chunk: each value from the extraction profile the run recorded (step 27 or 30), else the
 *     project's question settings, else the defaults ({@link QuestionSettings#resolve}). The run
 *     records the result on its first execution and keeps it through retries and FAILED refreshes;
 *     a STALE or ALL refresh resolves again, as it does for the audience. With every count 0
 *     ({@code perChunk: 0}) the run's sets and their vectors are deleted and the step finishes.</li>
 * <li><b>Audience.</b> The run records its question profile on its first execution and keeps it
 *     through retries and FAILED refreshes, so one document is written for one audience. A STALE
 *     or ALL refresh takes the project's current profile: selecting another profile and refreshing
 *     from step 60 is how a run changes audience.</li>
 * <li><b>Plan.</b> {@link QuestionPlan} decides which sets to delete, trim, and make, comparing each
 *     chunk with its own kind's count.</li>
 * <li><b>Reuse.</b> A chunk whose text, model, and prompt version match a chunk of an earlier run
 *     of the document gets a copy of its set: a re-run of an unchanged document calls no model.</li>
 * <li><b>Generate.</b> The rest, on virtual threads; the generator's semaphore keeps the chat
 *     server's load at {@code gata.questions.max-concurrent-calls}. Each chunk asks for its kind's
 *     count, and each set is stored as it returns, so a step stopped part way keeps what it finished.</li>
 * </ol>
 *
 * <p><b>Errors.</b> Questions are an aid to retrieval, not a requirement: a chunk without them is
 * still found by its content. So a problem with one chunk never stops the step. The chunk gets a
 * FAILED set, the step goes on, and the next attempt or a FAILED refresh tries it again:
 * <ul>
 * <li>an unusable answer: cut off at max-tokens twice (a repetition loop or a runaway reasoning
 *     pass), invalid JSON, or no usable question;</li>
 * <li>a call that timed out ({@link LlmException.TimedOut}): GATA's request-timeout or a gateway's 504.</li>
 * </ul>
 * Each failed call of a FAILED set is stored in gata_llm_failures with the request as sent, under
 * the chunk's id and {@link #label}, so it can be read through the failure API and sent again.
 * What the server causes stops the step with Retry, keeping the finished sets: a server that is
 * down or refuses work, or {@code gata.questions.max-consecutive-timeouts} chunks in a row timing
 * out, which points at a gateway timeout below what the chunks need. Every error names its chunk,
 * and the step's details list the ordinals of the chunks that failed. A run without a recorded
 * extraction profile fails, because step 30 records one before any chunk exists.
 */
@Component
public class QuestionStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(QuestionStepHandler.class);

    static final int STEP_ID = 60;

    /** Failed chunk ordinals listed in the step's details; the count is always complete. */
    static final int MAX_LISTED_FAILURES = 50;

    private static final Pattern SPACES = Pattern.compile("\\s+");

    private final QuestionRepository repository;
    private final ExtractionProfileService extractionProfiles;
    private final ProjectQuestionSettingsRepository projectSettings;
    private final QuestionProfileService questionProfiles;
    private final QuestionGenerator generator;
    private final QuestionProperties props;
    private final RunRefreshRepository refreshes;
    private final TokenCounter tokens;
    private final StepProgress progress;

    public QuestionStepHandler(QuestionRepository repository, ExtractionProfileService extractionProfiles,
                               ProjectQuestionSettingsRepository projectSettings, QuestionProfileService questionProfiles,
                               QuestionGenerator generator, QuestionProperties props, RunRefreshRepository refreshes,
                               TokenCounter tokens, StepProgress progress) {
        this.repository = repository;
        this.extractionProfiles = extractionProfiles;
        this.projectSettings = projectSettings;
        this.questionProfiles = questionProfiles;
        this.generator = generator;
        this.props = props;
        this.refreshes = refreshes;
        this.tokens = tokens;
        this.progress = progress;
    }

    @Override
    public int stepId() {
        return STEP_ID;
    }

    /**
     * The settings of this execution.
     *
     * @param sources where each value came from when resolved now; null when they were recorded by
     *                an earlier execution
     */
    private record Chosen(QuestionSettings settings, @Nullable Map<String, QuestionSettings.Layer> sources) {

        Object sourcesDetail() {
            return sources == null ? "recorded on the run by an earlier execution" : new TreeMap<>(sources);
        }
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
        String extractionName = extraction.name() + " v" + extraction.version();
        Refresh refresh = refreshes.forRun(ctx.runId());
        Chosen chosen = settings(ctx, run, refresh, extraction);
        QuestionSettings settings = chosen.settings();

        if (!settings.enabled()) {
            int deleted = repository.deleteRunSets(ctx.runId());
            LOG.info("Run {}: questions are off (extraction profile {}); {} sets deleted", ctx.runId(),
                    extractionName, deleted);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("questions", "off");
            details.put("extractionProfile", extractionName);
            details.put("settingsSources", chosen.sourcesDetail());
            details.put("deletedSets", deleted);
            return StepResult.done(details);
        }

        Resolved audience = audience(ctx, run, refresh);
        String model = generator.model();
        String promptVersion = QuestionPrompt.version(audience.profile());

        List<Candidate> candidates = repository.chunks(ctx.runId()).stream()
                .map(c -> new Candidate(c.chunkId(), c.ordinal(), c.kind(), c.header(), c.text(), tokens.count(c.text())))
                .toList();
        QuestionPlan plan = QuestionPlan.of(candidates, repository.sets(ctx.runId()), settings, refresh, model,
                promptVersion);

        repository.deleteSets(plan.delete());
        repository.trim(plan.trim());
        Set<UUID> reusedIds = new HashSet<>();
        // Reuse needs a set asked for at least the chunk's count, so chunks are matched one count at a time.
        Map<Integer, List<UUID>> missingByCount = plan.missing().stream().collect(Collectors.groupingBy(
                c -> settings.countFor(c.kind()), TreeMap::new, Collectors.mapping(Candidate::chunkId, Collectors.toList())));
        missingByCount.forEach((count, ids) -> reusedIds.addAll(
                repository.copyReusable(ctx.runId(), ids, count, model, promptVersion, audience.row().id())));
        List<Candidate> todo = plan.missing().stream().filter(c -> !reusedIds.contains(c.chunkId())).toList();

        StepProgress.Tracker tracker = progress.start(ctx.runId(), STEP_ID, todo.size());
        Generation generation = new Generation();
        StepResult stopped = generateAll(ctx, todo, audience, settings, tracker, generation);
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
        details.put("countsPerKind", settings.counts());
        details.put("minTokens", settings.minTokens());
        details.put("settingsSources", chosen.sourcesDetail());
        details.put("chunks", counts.chunks());
        details.put("selected", counts.selected());
        details.put("skippedKind", counts.skippedKind());
        details.put("skippedShort", counts.skippedShort());
        details.put("generated", generation.done.get());
        details.put("failed", generation.failed.get());
        details.put("failedChunks", generation.failedOrdinals());
        details.put("timedOut", generation.timedOut.get());
        details.put("reused", reusedIds.size());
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
        LOG.info("Run {}: questions for {} of {} chunks ({} generated, {} reused, {} kept, {} failed of which {} timed"
                        + " out), {} questions, profile {}, counts {}", ctx.runId(), counts.selected(), counts.chunks(),
                generation.done.get(), reusedIds.size(), counts.kept() + counts.trimmed(), generation.failed.get(),
                generation.timedOut.get(), totals.questions(), details.get("questionProfile"), settings.counts());
        return StepResult.done(details);
    }

    /**
     * The question settings of this execution: the ones the run recorded, unless a STALE or ALL
     * refresh asks for current ones or none are recorded yet. New settings are resolved from the
     * run's extraction profile and the project's settings and recorded before any set is written.
     */
    private Chosen settings(RunContext ctx, RunInfo run, Refresh refresh, ProfileRow extraction) {
        boolean takeCurrent = refresh.mode() == Refresh.Mode.STALE || refresh.mode() == Refresh.Mode.ALL;
        if (run.questionSettings() != null && !takeCurrent) {
            return new Chosen(run.questionSettings(), null);
        }
        QuestionSettings.Resolution resolved = QuestionSettings.resolve(
                extractionProfiles.conventions(extraction).profile().questions(), projectSettings.find(run.projectId()));
        if (!resolved.settings().equals(run.questionSettings())
                && !repository.setRunQuestionSettings(ctx.runId(), ctx.workerId(), resolved.settings())) {
            throw new CancellationException("Lease lost");
        }
        return new Chosen(resolved.settings(), resolved.sources());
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
        final AtomicLong timedOut = new AtomicLong();
        final AtomicLong outputTokens = new AtomicLong();
        final AtomicLong modelMs = new AtomicLong();
        /** Timeouts since the server last answered; any answer, usable or not, resets it. */
        final AtomicInteger timeoutsInARow = new AtomicInteger();
        final Queue<Integer> failedChunks = new ConcurrentLinkedQueue<>();

        List<Integer> failedOrdinals() {
            return failedChunks.stream().sorted().limit(MAX_LISTED_FAILURES).toList();
        }
    }

    /** @return null when every chunk has a stored set; otherwise the Retry that stops the step */
    private @Nullable StepResult generateAll(RunContext ctx, List<Candidate> todo, Resolved audience,
                                             QuestionSettings settings, StepProgress.Tracker tracker,
                                             Generation generation) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(todo.size());
            for (Candidate c : todo) {
                int count = settings.countFor(c.kind());
                futures.add(pool.submit(() -> {
                    generateOne(ctx, c, audience, count, tracker, generation);
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException ee) {
                    // Only server problems get here (see ask): the remaining chunks would hit the same
                    // one. Closing the pool interrupts them; finished sets stay for the next attempt.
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

    private void generateOne(RunContext ctx, Candidate c, Resolved audience, int count,
                             StepProgress.Tracker tracker, Generation generation) {
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        QuestionGenerator.Outcome outcome = ask(c, audience, count, generation);
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        repository.store(ctx.runId(), c.chunkId(), audience.row().id(), count, outcome, ItemRef.chunk(c.chunkId(), label(c)));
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
                generation.failedChunks.add(c.ordinal());
                if (f.outputTokens() != null) {
                    generation.outputTokens.addAndGet(f.outputTokens());
                }
                LOG.warn("Run {}: questions for {} [{}] failed ({} calls recorded), continuing with the next chunk: {}",
                        ctx.runId(), label(c), c.chunkId(), f.calls().size(), f.error());
                tracker.failed(item);
            }
        }
    }

    /**
     * One chunk's questions. A timeout becomes this chunk's Failure, so one chunk the model cannot
     * finish in time does not hold up the rest. {@code max-consecutive-timeouts} in a row stop the
     * step instead: then the server or a gateway is the cause, and every remaining chunk would wait
     * out the same timeout. Any other unavailability stops the step at once. Both name the chunk.
     */
    private QuestionGenerator.Outcome ask(Candidate c, Resolved audience, int count, Generation generation) {
        long start = System.nanoTime();
        try {
            QuestionGenerator.Outcome outcome = generator.generate(
                    new QuestionGenerator.Input(c.header(), c.kind(), c.text()), audience.profile(), count);
            generation.timeoutsInARow.set(0);   // the server answered, whatever the answer was
            return outcome;
        } catch (LlmException.TimedOut t) {
            int inARow = generation.timeoutsInARow.incrementAndGet();
            if (inARow >= props.maxConsecutiveTimeouts()) {
                throw new LlmException.Unavailable(("%d chunks in a row timed out, which points at the server or a"
                        + " gateway timeout, not the chunks; last %s: %s").formatted(inARow, label(c), t.getMessage()), t);
            }
            generation.timedOut.incrementAndGet();
            List<FailedCall> calls = new ArrayList<>(1);
            FailedCall.add(calls, FailedCall.Kind.TIMED_OUT, t);
            // The duration includes any wait for a call permit; the message has the call's own time.
            return new QuestionGenerator.Failure("Timed out: " + t.getMessage(), generator.model(),
                    QuestionPrompt.version(audience.profile()), (System.nanoTime() - start) / 1_000_000, null, calls);
        } catch (LlmException.Unavailable u) {
            throw new LlmException.Unavailable(label(c) + ": " + u.getMessage(), u);
        }
    }

    /**
     * How a chunk is named in errors, logs and failure records: its ordinal, its heading, and the
     * start of its text, enough to find it in the document without a database query. For example:
     * {@code chunk 42 "…> 3.2 Hydraulic reservoir" ("Remove the four bolts securing the reservoir…")}.
     * A long heading keeps its end, the most specific part of a breadcrumb.
     */
    static String label(Candidate c) {
        StringBuilder s = new StringBuilder("chunk ").append(c.ordinal());
        String header = flat(c.header());
        if (!header.isEmpty()) {
            s.append(" \"").append(header.length() <= 80 ? header : "…" + header.substring(header.length() - 79))
                    .append('"');
        }
        String text = flat(c.text());
        if (!text.isEmpty()) {
            s.append(" (\"").append(text.length() <= 60 ? text : text.substring(0, 59).stripTrailing() + "…")
                    .append("\")");
        }
        return s.toString();
    }

    private static String flat(@Nullable String s) {
        return s == null ? "" : SPACES.matcher(s).replaceAll(" ").strip();
    }
}
