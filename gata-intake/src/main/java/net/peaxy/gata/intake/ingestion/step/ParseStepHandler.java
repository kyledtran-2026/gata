package net.peaxy.gata.intake.ingestion.step;

import net.peaxy.gata.intake.ingestion.worker.RunRepository;
import net.peaxy.gata.intake.mineru.MineruException;
import net.peaxy.gata.intake.mineru.MineruProperties;
import net.peaxy.gata.intake.mineru.MineruService;
import net.peaxy.gata.intake.mineru.MineruService.TaskState;
import net.peaxy.gata.intake.mineru.MineruTask;
import net.peaxy.gata.intake.mineru.ParseSource;
import net.peaxy.gata.intake.mineru.content.StructuredContentReader;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Step 200: parse the document with MinerU 4 and store its artifacts under the run's
 * {@code mineru/} prefix.
 *
 * <p>MinerU parses PDFs and images at the configured tier, and Word, PowerPoint, OpenDocument,
 * RTF, EPUB and HTML files natively. Its result ZIP holds {@code markdown.md},
 * {@code middle_json.json}, {@code structured_content.json} and {@code images/}; this step stores
 * the ZIP and unpacks it. Later steps read {@code structured_content.json} through
 * {@link net.peaxy.gata.intake.extraction.profile.ContentLists}; a result without it fails the step,
 * since nothing after parsing could use the run.
 *
 * <p>The task id is saved on the run as soon as MinerU has the file, so a worker that takes over
 * after a crash resumes polling instead of submitting again.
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

    static final Step STEP = Step.PARSE_MINERU;

    @Override
    public Step step() {
        return STEP;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        try {
            MineruTask task = ctx.mineruTaskId() != null
                    ? new MineruTask(ctx.mineruTaskId(), ctx.mineruBaseUrl())
                    : submit(ctx);
            TaskState state = mineru.awaitCompletion(task, Instant.now().plus(mineruProps.taskTimeout()), ctx.leaseHeld());
            return store(ctx, task, state);
        } catch (MineruException e) {
            return switch (e) {
                // Includes a server that stopped answering past gata.mineru.unreachable-grace while parsing.
                case MineruException.Unavailable u -> StepResult.paused(ModelService.MINERU, u.getMessage());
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
        ParseSource source = new ParseSource(ctx.documentObjectName() + "." + ctx.fileExt(), ctx.sourceContentType(),
                ctx.sourceSize(), () -> store.open(ctx.sourceKey()));
        MineruTask task = mineru.submit(source);
        if (!runs.setMineruTask(ctx.runId(), ctx.workerId(), task.taskId(), task.baseUrl())) {
            LOG.warn("Run {} lost its lease after submitting MinerU task {}", ctx.runId(), task.taskId());
        }
        return task;
    }

    private StepResult store(RunContext ctx, MineruTask task, TaskState state) throws IOException {
        Path zip = MineruArchive.tempFile();
        try {
            long zipBytes = mineru.downloadResult(task, state, zip);
            String mineruPrefix = ObjectKeys.mineruPrefix(ctx.runPrefix());
            // Remove output of an earlier attempt so no stale files remain.
            store.deletePrefix(mineruPrefix);
            store.put(ObjectKeys.mineruZip(ctx.runPrefix()), zip, "application/zip");
            MineruArchive.Stats stats = MineruArchive.extract(zip, mineruPrefix, store);

            if (store.head(mineruPrefix + StructuredContentReader.FILE_NAME).isEmpty()) {
                throw new MineruException.Protocol("MinerU task " + task.taskId() + " returned no "
                        + StructuredContentReader.FILE_NAME);
            }

            LOG.info("Run {}: stored MinerU output ({} files, {} images, {} bytes; tier {}, MinerU {})", ctx.runId(),
                    stats.files(), stats.images(), stats.bytes(), state.tier(), state.parserVersion());
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("mineruTaskId", task.taskId());
            details.put("mineruBaseUrl", task.baseUrl().toString());
            details.put("tier", state.tier());
            details.put("mineruVersion", state.parserVersion());
            details.put("parseMs", state.durationMs());
            details.put("zipBytes", zipBytes);
            details.put("files", stats.files());
            details.put("images", stats.images());
            details.values().removeIf(Objects::isNull);
            return StepResult.done(details);
        } finally {
            Files.deleteIfExists(zip);
        }
    }
}
