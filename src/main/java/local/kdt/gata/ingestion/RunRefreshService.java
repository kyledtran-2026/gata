package local.kdt.gata.ingestion;

import local.kdt.gata.ingestion.model.RunStatus;
import local.kdt.gata.ingestion.step.Refresh;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/**
 * Re-runs a run from a step, with a refresh mode that tells the model steps which stored results
 * to redo (see {@link Refresh}). For catching a run up with a new model, prompt, or pipeline step,
 * or retrying the descriptions that failed; a new run (upload with incrementRun) is the way to
 * start over from parsing.
 *
 * <p>Every step from {@code fromStep} on runs again, not only the model steps, because later steps
 * are built from earlier results: chunks (30) include image and table descriptions, and embeddings
 * (70) are made from chunks. While the refresh runs the run is not completed, but the document
 * keeps it as its active run, so its existing data stays searchable until it is replaced.
 *
 * <p><b>Step list.</b> A run copies its document type's step list when it is created, so changing
 * the pipeline does not disturb runs in progress. A refresh copies it again: catching a run up
 * with the pipeline includes its steps, and without this a step added later (table re-extraction,
 * 26) would be skipped by every older run, and {@code fromStep} could not even name it. Steps the
 * pipeline gained or dropped are logged.
 */
@Service
public class RunRefreshService {

    private static final Logger LOG = LoggerFactory.getLogger(RunRefreshService.class);

    /** Parsing; refreshing from it or earlier would change element indexes under the stored results. */
    static final int PARSE_STEP = 20;

    private final RunRefreshRepository refreshes;
    private final IngestionService ingestion;

    public RunRefreshService(RunRefreshRepository refreshes, IngestionService ingestion) {
        this.refreshes = refreshes;
        this.ingestion = ingestion;
    }

    public RunStatus refresh(UUID runId, int fromStep, Refresh.Mode mode) {
        if (mode == Refresh.Mode.NONE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode must be STALE, ALL, or FAILED");
        }
        RunRefreshRepository.RunState state = refreshes.state(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found"));
        if (fromStep <= PARSE_STEP) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fromStep must come after parsing (step "
                    + PARSE_STEP + "); upload with incrementRun=true to start a new run from the beginning");
        }
        if (!state.currentSteps().contains(fromStep)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Step " + fromStep + " is not in the document type's step list " + state.currentSteps());
        }
        if (!refreshes.request(runId, fromStep, mode)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Run " + runId + " is " + state.stepStatus()
                    + "; only DONE or FAILED runs can be refreshed");
        }
        if (!state.added().isEmpty() || !state.removed().isEmpty()) {
            LOG.info("Run {}: step list {} -> {} (added {}, removed {})", runId, state.runSteps(),
                    state.currentSteps(), state.added(), state.removed());
        }
        LOG.info("Run {}: refresh {} from step {}", runId, mode, fromStep);
        return ingestion.runStatus(runId);
    }
}
