package local.kdt.gata.ingestion.step;

import local.kdt.gata.ingestion.worker.RunRepository;
import local.kdt.gata.mineru.MineruException;
import local.kdt.gata.mineru.MineruProperties;
import local.kdt.gata.mineru.MineruService;
import local.kdt.gata.mineru.MineruTask;
import local.kdt.gata.mineru.ParseSource;
import local.kdt.gata.objectstore.ObjectInfo;
import local.kdt.gata.objectstore.ObjectKeys;
import local.kdt.gata.objectstore.ObjectStoreException;
import local.kdt.gata.objectstore.ObjectStoreService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Step 20: parse the document with MinerU and store its artifacts (Phase 1 design, section 8.3).
 *
 * <p>The task id is saved on the run as soon as MinerU accepts the document, so a worker that takes
 * over after a crash resumes polling instead of submitting again.
 */
@Component
public class ParseStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ParseStepHandler.class);

    private final MineruService mineru;
    private final MineruProperties mineruProps;
    private final ObjectStoreService store;
    private final RunRepository runs;

    public ParseStepHandler(MineruService mineru, MineruProperties mineruProps, ObjectStoreService store, RunRepository runs) {
        this.mineru = mineru;
        this.mineruProps = mineruProps;
        this.store = store;
        this.runs = runs;
    }

    @Override
    public int stepId() {
        return 20;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        try {
            MineruTask task = ctx.mineruTaskId() != null
                    ? new MineruTask(ctx.mineruTaskId(), ctx.mineruBaseUrl())
                    : submit(ctx);
            mineru.awaitCompletion(task, Instant.now().plus(mineruProps.taskTimeout()), ctx.leaseHeld());
            return store(ctx, task);
        } catch (MineruException e) {
            return switch (e) {
                case MineruException.Unavailable u -> StepResult.retry(u.getMessage());
                case MineruException.TaskLost lost -> {
                    // Forget the task so the next attempt submits the document again.
                    runs.clearMineruTask(ctx.runId(), ctx.workerId());
                    yield StepResult.retry(lost.getMessage());
                }
                case MineruException.TaskFailed f -> StepResult.fail(f.getMessage());
                case MineruException.Protocol p -> StepResult.fail(p.getMessage());
            };
        } catch (ObjectStoreException | IOException e) {
            return StepResult.retry("Storing MinerU output failed: " + e.getMessage());
        }
    }

    private MineruTask submit(RunContext ctx) {
        // Use the PDF from step 15 if the document was converted.
        String convertedKey = ObjectKeys.convertedPdf(ctx.runPrefix(), ctx.documentObjectName());
        Optional<ObjectInfo> converted = store.head(convertedKey);
        ParseSource source = converted
                .map(c -> new ParseSource(ctx.documentObjectName() + ".pdf", "application/pdf", c.size(),
                        () -> store.open(convertedKey)))
                .orElseGet(() -> new ParseSource(ctx.documentObjectName() + "." + ctx.fileExt(), ctx.sourceContentType(),
                        ctx.sourceSize(), () -> store.open(ctx.sourceKey())));

        MineruTask task = mineru.submit(source);
        if (!runs.setMineruTask(ctx.runId(), ctx.workerId(), task.taskId(), task.baseUrl())) {
            LOG.warn("Run {} lost its lease after submitting MinerU task {}", ctx.runId(), task.taskId());
        }
        return task;
    }

    private StepResult store(RunContext ctx, MineruTask task) throws IOException {
        Path zip = MineruArchive.tempFile();
        try {
            long zipBytes = mineru.downloadResult(task, zip);
            String mineruPrefix = ObjectKeys.mineruPrefix(ctx.runPrefix());
            // Remove output of an earlier attempt so no stale files remain.
            store.deletePrefix(mineruPrefix);
            store.put(ObjectKeys.mineruZip(ctx.runPrefix()), zip, "application/zip");
            MineruArchive.Stats stats = MineruArchive.extract(zip, mineruPrefix, store);
            LOG.info("Run {}: stored MinerU output ({} files, {} images, {} bytes)", ctx.runId(), stats.files(),
                    stats.images(), stats.bytes());
            return StepResult.done(Map.of(
                    "mineruTaskId", task.taskId(),
                    "mineruBaseUrl", task.baseUrl().toString(),
                    "zipBytes", zipBytes,
                    "files", stats.files(),
                    "images", stats.images()));
        } finally {
            Files.deleteIfExists(zip);
        }
    }
}
