package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.facets.DocumentFacetRepository.StoredSet;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * Step 650: what the document covers (make, models, components, years, document type), so search can
 * look in the right manuals first.
 *
 * <p>One chat call per document. It runs after chunking although it needs no chunk of its own: a
 * refresh from chunking or earlier writes new chunks and loses their questions, while a refresh from
 * here asks this one call again and keeps chunks, questions and vectors.
 *
 * <p>A document whose text sent, model and prompt are unchanged keeps its facets without a call, also
 * across runs. A STALE refresh therefore does nothing extra; ALL asks again whatever is stored.
 *
 * <p>Optional: a document without facets is still found by its content. An answer that cannot be used
 * leaves the step PARTIAL, keeps earlier facets and records the failed calls; the next execution asks
 * again. A server that does not answer pauses the chat service, as in every model step.
 */
@Component
public class DocumentFacetStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentFacetStepHandler.class);

    static final Step STEP = Step.DOCUMENT_FACETS;

    private final DocumentFacetRepository repository;
    private final FacetProposer proposer;
    private final FacetProperties props;
    private final RunRefreshRepository refreshes;
    private final StepProgress progress;

    public DocumentFacetStepHandler(DocumentFacetRepository repository, FacetProposer proposer, FacetProperties props,
                                    RunRefreshRepository refreshes, StepProgress progress) {
        this.repository = repository;
        this.proposer = proposer;
        this.props = props;
        this.refreshes = refreshes;
        this.progress = progress;
    }

    @Override
    public Step step() {
        return STEP;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        if (!props.enabled()) {
            return StepResult.done(Map.of("facets", "off"));
        }
        FacetInput input = FacetInput.of(repository.document(ctx.runId()), props.openingPages(), props.maxInputChars());
        String sha = input.sha256();
        String model = proposer.model();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("model", model);
        details.put("promptVersion", FacetPrompt.VERSION);
        details.put("inputChars", input.prompt().length());

        StoredSet stored = repository.set(ctx.documentId()).orElse(null);
        if (stored != null && upToDate(stored, sha, model, refreshes.forRun(ctx.runId()))) {
            details.put("kept", true);
            addTotals(details, ctx);
            return StepResult.done(details, ItemCounts.allOk(1));
        }

        StepProgress.Tracker tracker = progress.start(ctx.runId(), STEP, 1);
        FacetProposer.Outcome outcome;
        try {
            outcome = proposer.propose(input);
        } catch (LlmException.Unavailable down) {
            return StepResult.paused(ModelService.CHAT, "Chat model unavailable: " + down.getMessage());
        }
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        details.put("durationMs", outcome.durationMs());
        return switch (outcome) {
            case FacetProposer.Result r -> {
                repository.store(ctx.runId(), ctx.documentId(), sha, model, FacetPrompt.VERSION, r);
                tracker.done(ctx.originalFilename());
                details.put("outputTokens", r.outputTokens());
                details.put("refused", r.checked().refused().size());
                addTotals(details, ctx);
                LOG.info("Run {}: {} covers {} ({} refused)", ctx.runId(), ctx.originalFilename(),
                        r.checked().accepted().stream().map(a -> a.facet() + " " + a.value()).toList(),
                        r.checked().refused().size());
                yield StepResult.done(details, ItemCounts.allOk(1));
            }
            case FacetProposer.Failure f -> {
                repository.storeFailure(ctx.runId(), ctx.documentId(), sha, model, FacetPrompt.VERSION, f,
                        ItemRef.document("document \"" + ctx.originalFilename() + "\""));
                tracker.failed(ctx.originalFilename());
                addTotals(details, ctx);
                LOG.warn("Run {}: no usable facets for {}: {}", ctx.runId(), ctx.originalFilename(), f.error());
                yield StepResult.done(details, new ItemCounts(1, 0, 1, 0, f.error()));
            }
        };
    }

    /**
     * Whether the stored set answers for the document as it is now. The input hash changes with the
     * document's text and its subject, so it needs no refresh to be noticed; {@link Refresh#redo} adds
     * what an ALL refresh asks for.
     */
    static boolean upToDate(StoredSet set, String inputSha256, String model, Refresh refresh) {
        return set.status() == GenerationStatus.DONE
                && set.inputSha256().equals(inputSha256)
                && set.model().equals(model)
                && set.promptVersion().equals(FacetPrompt.VERSION)
                && !refresh.redo(set.model(), set.promptVersion(), set.created(), model, FacetPrompt.VERSION);
    }

    private void addTotals(Map<String, Object> details, RunContext ctx) {
        DocumentFacetRepository.Totals totals = repository.totals(ctx.documentId());
        details.put("proposed", totals.proposed());
        details.put("confirmed", totals.confirmed());
        details.put("rejected", totals.rejected());
    }
}
