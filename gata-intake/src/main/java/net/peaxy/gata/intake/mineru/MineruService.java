package net.peaxy.gata.intake.mineru;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.intake.mineru.MineruApi.CreatedFile;
import net.peaxy.gata.intake.mineru.MineruApi.CreatedTask;
import net.peaxy.gata.intake.mineru.MineruApi.FileDetail;
import net.peaxy.gata.intake.mineru.MineruApi.TaskDetail;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Client for MinerU 4: chooses where to send a document, submits it through the Tasks API,
 * reports and waits for its state, and downloads the result ZIP (Markdown, Middle JSON,
 * Structured Content, and images).
 *
 * <p>Files are streamed in both directions; nothing is held in memory in full. All requests use
 * HTTP/1.1 with an exact Content-Length.
 *
 * <p>Storing the task on the run, extracting the archive, and writing to the object store are the
 * parse step's job, not this class's.
 */
@Service
@EnableConfigurationProperties(MineruProperties.class)
public class MineruService implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(MineruService.class);

    /**
     * A task's state with what the parse step records about it.
     *
     * @param resultUrl     where the result ZIP is, under the task's base URL; set when completed
     * @param error         MinerU's reason when the file failed
     * @param tier          tier that actually parsed the file (flash for Office and HTML files)
     * @param parserVersion MinerU version that parsed it
     */
    public record TaskState(MineruTaskStatus status, @Nullable URI resultUrl, @Nullable String error,
                            @Nullable String tier, @Nullable Long durationMs, @Nullable String parserVersion) {
    }

    private final MineruProperties props;
    private final MineruLoad load;
    private final JsonMapper json;
    private final HttpClient http;

    public MineruService(MineruProperties props, MineruLoad load, JsonMapper json) {
        this.props = props;
        this.load = load;
        this.json = json;
        // HTTP/1.1 only. The JDK client defaults to HTTP/2 and then adds h2c upgrade headers to plain
        // http:// requests, which MinerU's server (uvicorn) does not support. Redirects are followed
        // by hand (see download), because MinerU reports URLs with its own listening address.
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(props.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    // ---------------------------------------------------------------- submit

    /** {@link #submit(ParseSource, MineruProperties.ParseOptions)} with the configured options. */
    public MineruTask submit(ParseSource source) {
        return submit(source, props.parseOptions());
    }

    /**
     * Creates a task for the document and uploads its bytes. Returns once MinerU has the file, so
     * a task stored on the run always has its file. If the upload fails, the task is cancelled,
     * since MinerU would otherwise keep it waiting for its file until the upload link expires.
     *
     * @param options the tier and OCR mode to send: the parse step passes the configured options
     *                with the document's own override applied
     */
    public MineruTask submit(ParseSource source, MineruProperties.ParseOptions options) {
        URI base = chooseBaseUrl();
        String name = safeFilename(source.filename());
        Map<String, Object> body = taskRequest(name, source.contentLength(), options);

        HttpRequest create = HttpRequest.newBuilder(endpoint(base, "/v1/tasks"))
                .timeout(props.readTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(BodyPublishers.ofString(json.writeValueAsString(body), UTF_8))
                .build();
        HttpResponse<String> response = send(create, BodyHandlers.ofString(UTF_8), "submit " + name);
        if (response.statusCode() / 100 != 2) {
            throw httpError("submit " + name, response.statusCode(), response.body(), false);
        }
        CreatedTask created = read(response.body(), CreatedTask.class, "POST /v1/tasks");
        if (created.taskId() == null || created.files() == null || created.files().size() != 1) {
            throw new MineruException.Protocol("MinerU /v1/tasks returned no task with one file: "
                    + abbreviate(response.body()));
        }
        MineruTask task = new MineruTask(created.taskId(), base);
        CreatedFile file = created.files().getFirst();
        if (file.upload() == null || file.upload().url() == null) {
            cancelQuietly(task);
            throw new MineruException.Protocol("MinerU task " + task.taskId() + " returned no upload link");
        }
        try {
            upload(task, file, source, name);
        } catch (MineruException | CancellationException e) {
            cancelQuietly(task);
            throw e;
        }
        LOG.info("Submitted {} ({} bytes) to {} as task {} (ocr_mode {}, tier {})", name, source.contentLength(), base,
                task.taskId(), options.ocrMode().value(), options.tier() == null ? "server's choice" : options.tier().value());
        return task;
    }

    /**
     * The JSON manifest of {@code POST /v1/tasks}: one file, the OCR mode, the tier when one is
     * requested (without it the server picks its best), and the default output formats. Kept apart
     * so the request MinerU receives can be checked without a server.
     */
    static Map<String, Object> taskRequest(String fileName, long bytes, MineruProperties.ParseOptions options) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("files", List.of(Map.of("file_name", fileName, "bytes", bytes)));
        if (options.tier() != null) {
            body.put("tier", options.tier().value());
        }
        body.put("ocr_mode", options.ocrMode().value());
        body.put("output_formats", List.of("default"));
        return body;
    }

    private void upload(MineruTask task, CreatedFile file, ParseSource source, String name) {
        HttpRequest.Builder put = HttpRequest.newBuilder(MineruApi.rebase(task.baseUrl(), file.upload().url()))
                .timeout(props.readTimeout())
                // fromPublisher gives the stream a known length; ofInputStream alone reports unknown.
                .PUT(BodyPublishers.fromPublisher(BodyPublishers.ofInputStream(source.opener()), source.contentLength()));
        Map<String, String> headers = file.upload().headers() == null ? Map.of() : file.upload().headers();
        headers.forEach((header, value) -> {
            if (!MineruApi.RESTRICTED_HEADERS.contains(header.toLowerCase(Locale.ROOT)) && value != null) {
                put.header(header, value);
            }
        });
        HttpResponse<String> response = send(put.build(), BodyHandlers.ofString(UTF_8), "upload of " + name);
        if (response.statusCode() / 100 != 2) {
            throw httpError("upload of " + name, response.statusCode(), response.body(), false);
        }
    }

    // ---------------------------------------------------------------- state

    /** Current state of a task. Throws {@link MineruException.TaskLost} if MinerU no longer knows it. */
    public TaskState state(MineruTask task) {
        HttpRequest request = get(endpoint(task.baseUrl(), "/v1/tasks/" + task.taskId()), props.readTimeout());
        HttpResponse<String> response = send(request, BodyHandlers.ofString(UTF_8), "status of task " + task.taskId());
        if (response.statusCode() != 200) {
            throw httpError("status of task " + task.taskId(), response.statusCode(), response.body(), true);
        }
        TaskDetail detail = read(response.body(), TaskDetail.class, "GET /v1/tasks/" + task.taskId());
        FileDetail file = MineruApi.onlyFile(detail, task.taskId());
        MineruTaskStatus status = MineruTaskStatus.parse(file.status());
        URI result = status == MineruTaskStatus.COMPLETED && file.resultUrl() != null
                ? MineruApi.rebase(task.baseUrl(), file.resultUrl()) : null;
        String error = status == MineruTaskStatus.FAILED
                ? MineruApi.errorText(file.error() != null ? file.error() : detail.error()) : null;
        TaskState state = new TaskState(status, result, error,
                file.parse() == null ? null : file.parse().tier(),
                file.parse() == null ? null : file.parse().durationMs(),
                file.parse() == null ? null : file.parse().parserVersion());
        LOG.debug("MinerU task {} is {}", task.taskId(), status);
        return state;
    }

    public MineruTaskStatus status(MineruTask task) {
        return state(task).status();
    }

    /**
     * Polls until the task completes and returns its final state, with the result URL.
     *
     * <p>A poll that cannot reach the server (connection refused, timeout, HTTP 5xx or 429) does not
     * end the wait: polling continues for up to {@code gata.mineru.unreachable-grace}. A MinerU
     * restart takes minutes (model load and vLLM warm-up), longer than the worker's retry backoff, so
     * ending the attempt on the first refused connection would use up every attempt while the server
     * is still starting. When the server answers again it either still has the task, and the wait
     * goes on, or answers 404, and the task is reported lost and submitted again.
     *
     * @param deadline    when to give up; the task is then reported as lost so it is submitted again
     * @param keepRunning checked before every poll; the parse step passes "do I still hold the lease"
     * @throws MineruException.TaskFailed  MinerU could not parse the document, or the task was cancelled
     * @throws MineruException.TaskLost    MinerU no longer knows the task, or the deadline passed
     * @throws MineruException.Unavailable the server did not answer for longer than the grace period
     * @throws CancellationException       keepRunning returned false or the thread was interrupted
     */
    public TaskState awaitCompletion(MineruTask task, Instant deadline, BooleanSupplier keepRunning) {
        Instant unreachableSince = null;
        while (true) {
            if (!keepRunning.getAsBoolean()) {
                throw new CancellationException("Stopped waiting for MinerU task " + task.taskId());
            }
            TaskState state;
            try {
                state = state(task);
            } catch (MineruException.Unavailable e) {
                Instant now = Instant.now();
                if (unreachableSince == null) {
                    unreachableSince = now;
                    LOG.warn("MinerU task {}: {} is not answering; polling for up to {} before giving up: {}",
                            task.taskId(), task.baseUrl(), props.unreachableGrace(), e.getMessage());
                } else if (Duration.between(unreachableSince, now).compareTo(props.unreachableGrace()) > 0) {
                    throw new MineruException.Unavailable("MinerU at " + task.baseUrl() + " did not answer for "
                            + props.unreachableGrace() + " while task " + task.taskId() + " was running: "
                            + e.getMessage(), e);
                }
                if (now.isAfter(deadline)) {
                    throw new MineruException.TaskLost("MinerU task " + task.taskId() + " did not finish by " + deadline);
                }
                sleep(props.pollInterval());
                continue;
            }
            if (unreachableSince != null) {
                LOG.info("MinerU task {}: {} answers again after {}s", task.taskId(), task.baseUrl(),
                        Duration.between(unreachableSince, Instant.now()).toSeconds());
                unreachableSince = null;
            }
            switch (state.status()) {
                case COMPLETED -> {
                    if (state.resultUrl() == null) {
                        throw new MineruException.Protocol("MinerU task " + task.taskId() + " completed without a result_url");
                    }
                    return state;
                }
                case FAILED -> throw new MineruException.TaskFailed("MinerU could not parse the document (task "
                        + task.taskId() + "): " + state.error());
                case PENDING, PROCESSING -> {
                    // still working
                }
            }
            if (Instant.now().isAfter(deadline)) {
                cancelQuietly(task); // frees MinerU's worker for the resubmitted task
                throw new MineruException.TaskLost("MinerU task " + task.taskId() + " did not finish by " + deadline);
            }
            sleep(props.pollInterval());
        }
    }

    // ---------------------------------------------------------------- result

    /**
     * Streams the result ZIP of a completed task to {@code target}, replacing any existing file.
     * A result MinerU no longer has (404, 410) is a lost task: the document is submitted again.
     *
     * @return size of the archive in bytes
     */
    public long downloadResult(MineruTask task, TaskState state, Path target) {
        if (state.resultUrl() == null) {
            throw new MineruException.Protocol("MinerU task " + task.taskId() + " has no result_url");
        }
        String what = "result of task " + task.taskId();
        HttpResponse<Path> response = download(state.resultUrl(), target, what);
        if (response.statusCode() / 100 == 3) {
            // MinerU may redirect to a signed or storage URL. One hop: a URL on MinerU's own /v1/
            // routes is rebased like every other URL MinerU reports; anything else is followed as given.
            String location = response.headers().firstValue("Location")
                    .orElseThrow(() -> new MineruException.Protocol("MinerU " + what + " redirected without a Location"));
            URI next = location.contains(MineruApi.API_ROOT) ? MineruApi.rebase(task.baseUrl(), location)
                    : URI.create(location);
            response = download(next, target, what);
        }
        return switch (response.statusCode()) {
            case 200 -> {
                try {
                    long size = Files.size(target);
                    LOG.info("Downloaded result of MinerU task {} ({} bytes)", task.taskId(), size);
                    yield size;
                } catch (IOException e) {
                    throw new MineruException.Unavailable("Cannot read downloaded result " + target, e);
                }
            }
            case 404, 410 -> throw new MineruException.TaskLost("MinerU no longer has the " + what
                    + " (HTTP " + response.statusCode() + ")");
            default -> throw httpError(what, response.statusCode(), "", true);
        };
    }

    private HttpResponse<Path> download(URI uri, Path target, String what) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(props.readTimeout())
                .header("Accept", "application/zip")
                .GET()
                .build();
        // Write the body to the file only for 200; any other response body is discarded.
        BodyHandler<Path> handler = info -> info.statusCode() == 200
                ? BodySubscribers.ofFile(target, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)
                : BodySubscribers.replacing(null);
        return send(request, handler, what);
    }

    // ---------------------------------------------------------------- health and routing

    /** Health of every configured MinerU server, for the actuator health indicator. */
    public Map<URI, Boolean> health() {
        Map<URI, Boolean> result = new LinkedHashMap<>();
        props.baseUrls().forEach(url -> result.put(url, isHealthy(url)));
        return result;
    }

    /**
     * Router mode: the router. Instances mode: the healthy instance with the fewest open GATA tasks.
     * Counts come from the database, so they include tasks submitted by other GATA instances.
     */
    private URI chooseBaseUrl() {
        if (props.mode() == MineruProperties.Mode.ROUTER) {
            return props.routerUrl();
        }
        Map<URI, Long> open = load.openTasksByBaseUrl();
        List<URI> healthy = props.instances().stream().filter(this::isHealthy).toList();
        return healthy.stream()
                .min(Comparator.comparingLong(url -> open.getOrDefault(url, 0L)))
                .orElseThrow(() -> new MineruException.Unavailable("No healthy MinerU instance among " + props.instances()));
    }

    private boolean isHealthy(URI base) {
        try {
            HttpResponse<Void> response = http.send(get(endpoint(base, "/v1/health"), props.healthTimeout()),
                    BodyHandlers.discarding());
            return response.statusCode() == 200;
        } catch (IOException e) {
            LOG.warn("MinerU service at {} is not reachable: {}", base, e.toString());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Best effort: a task that cannot be cancelled expires on MinerU's side. */
    private void cancelQuietly(MineruTask task) {
        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint(task.baseUrl(), "/v1/tasks/" + task.taskId() + "/cancel"))
                    .timeout(props.healthTimeout())
                    .POST(BodyPublishers.noBody())
                    .build();
            http.send(request, BodyHandlers.discarding());
        } catch (IOException e) {
            LOG.debug("Cancelling MinerU task {} failed: {}", task.taskId(), e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    @PreDestroy
    public void close() {
        http.close();
    }

    // ---------------------------------------------------------------- helpers

    /**
     * MinerU 4 accepts any base name without {@code / \ :} or control characters; GATA keeps it to
     * plain ASCII so names are the same in logs, archives, and object keys.
     */
    static String safeFilename(String filename) {
        String safe = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return safe.isBlank() || safe.equals(".") || safe.equals("..") ? "document" : safe;
    }

    private <T> T read(String body, Class<T> type, String what) {
        try {
            return json.readValue(body, type);
        } catch (JacksonException e) {
            throw new MineruException.Protocol("MinerU " + what + " returned unreadable JSON: " + e.getOriginalMessage());
        }
    }

    private <T> HttpResponse<T> send(HttpRequest request, BodyHandler<T> handler, String what) {
        try {
            return http.send(request, handler);
        } catch (IOException e) {
            // Includes connection refused, connection reset, and HttpTimeoutException.
            throw new MineruException.Unavailable("MinerU " + what + " at " + request.uri().getAuthority()
                    + " failed: " + describe(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted during MinerU " + what);
        }
    }

    /**
     * The exception with its causes. The JDK client's ConnectException often has no message, and
     * the reason (connection refused, no route to host, unresolved name) is only in its cause.
     */
    static String describe(Throwable e) {
        StringBuilder text = new StringBuilder(e.toString());
        for (Throwable cause = e.getCause(); cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            text.append(" <- ").append(cause);
        }
        return text.toString();
    }

    private static HttpRequest get(URI uri, Duration timeout) {
        return HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/json").GET().build();
    }

    /** Joins a base URL and a path. URI.resolve is not used because it drops the slash when the base has no path. */
    private static URI endpoint(URI base, String path) {
        return URI.create(base + path);
    }

    /**
     * 5xx and 429 are worth retrying; 404 on a task means MinerU forgot it (expired, or the
     * instance restarted); anything else is a request MinerU will keep refusing.
     */
    static MineruException httpError(String what, int status, String body, boolean taskScoped) {
        String message = "MinerU " + what + " returned HTTP " + status + (body.isBlank() ? "" : ": " + abbreviate(body));
        if (status == 429 || status >= 500) {
            return new MineruException.Unavailable(message);
        }
        if ((status == 404 || status == 410) && taskScoped) {
            return new MineruException.TaskLost(message);
        }
        return new MineruException.Protocol(message);
    }

    private static String abbreviate(String s) {
        return s.length() <= 500 ? s : s.substring(0, 500) + "...";
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting for MinerU");
        }
    }
}
