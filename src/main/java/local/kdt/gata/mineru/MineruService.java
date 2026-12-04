package local.kdt.gata.mineru;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Client for the MinerU API: chooses where to send a document, submits it, reports task status,
 * waits for completion, and downloads the result archive.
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
    private static final String CRLF = "\r\n";

    private final MineruProperties props;
    private final MineruLoad load;
    private final JsonMapper json;
    private final HttpClient http;

    public MineruService(MineruProperties props, MineruLoad load, JsonMapper json) {
        this.props = props;
        this.load = load;
        this.json = json;
        // HTTP/1.1 only. The JDK client defaults to HTTP/2 and then adds h2c upgrade headers to plain
        // http:// requests, which MinerU's server (uvicorn) does not support.
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(props.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** Submits a document for asynchronous parsing and returns the task with the base URL that owns it. */
    public MineruTask submit(ParseSource source) {
        URI base = chooseBaseUrl();
        String boundary = "gata-" + UUID.randomUUID();
        HttpRequest request = HttpRequest.newBuilder(endpoint(base, "/tasks"))
                .timeout(props.readTimeout())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("Accept", "application/json")
                .POST(multipartBody(boundary, source))
                .build();

        HttpResponse<String> response = send(request, BodyHandlers.ofString(UTF_8), "submit " + source.filename());
        if (response.statusCode() / 100 != 2) {
            throw httpError("submit " + source.filename(), response.statusCode(), response.body(), false);
        }
        String taskId = json.readTree(response.body()).path("task_id").asText("");
        if (taskId.isBlank()) {
            throw new MineruException.Protocol("MinerU /tasks returned no task_id: " + abbreviate(response.body()));
        }
        LOG.info("Submitted {} ({} bytes) to {} as task {}", source.filename(), source.contentLength(), base, taskId);
        return new MineruTask(taskId, base);
    }

    /** Current state of a task. Throws {@link MineruException.TaskLost} if MinerU no longer knows it. */
    public MineruTaskStatus status(MineruTask task) {
        HttpRequest request = get(endpoint(task.baseUrl(), "/tasks/" + task.taskId()), props.readTimeout());
        HttpResponse<String> response = send(request, BodyHandlers.ofString(UTF_8), "status of task " + task.taskId());
        if (response.statusCode() != 200) {
            throw httpError("status of task " + task.taskId(), response.statusCode(), response.body(), true);
        }
        MineruTaskStatus status = MineruTaskStatus.parse(json.readTree(response.body()).path("status").asText(""));
        LOG.debug("MinerU task {} is {}", task.taskId(), status);
        return status;
    }

    /**
     * Polls until the task completes.
     *
     * @param deadline    when to give up; the task is then reported as lost so it is submitted again
     * @param keepRunning checked before every poll; the parse step passes "do I still hold the lease"
     * @throws MineruException.TaskFailed  MinerU could not parse the document
     * @throws MineruException.TaskLost    MinerU no longer knows the task, or the deadline passed
     * @throws CancellationException       keepRunning returned false or the thread was interrupted
     */
    public void awaitCompletion(MineruTask task, Instant deadline, BooleanSupplier keepRunning) {
        while (true) {
            if (!keepRunning.getAsBoolean()) {
                throw new CancellationException("Stopped waiting for MinerU task " + task.taskId());
            }
            switch (status(task)) {
                case COMPLETED -> {
                    return;
                }
                case FAILED -> throw new MineruException.TaskFailed("MinerU could not parse the document (task " + task.taskId() + ")");
                case PENDING, PROCESSING -> {
                    // still working
                }
            }
            if (Instant.now().isAfter(deadline)) {
                throw new MineruException.TaskLost("MinerU task " + task.taskId() + " did not finish by " + deadline);
            }
            sleep(props.pollInterval());
        }
    }

    /**
     * Streams the result archive of a completed task to {@code target}, replacing any existing file.
     *
     * @return size of the archive in bytes
     */
    public long downloadResult(MineruTask task, Path target) {
        HttpRequest request = HttpRequest.newBuilder(endpoint(task.baseUrl(), "/tasks/" + task.taskId() + "/result"))
                .timeout(props.readTimeout())
                .header("Accept", "application/zip")
                .GET()
                .build();
        // Write the body to the file only for 200; any other response body is discarded.
        BodyHandler<Path> handler = info -> info.statusCode() == 200
                ? BodySubscribers.ofFile(target, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING)
                : BodySubscribers.replacing(null);

        HttpResponse<Path> response = send(request, handler, "result of task " + task.taskId());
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
            case 202 -> throw new MineruException.Unavailable("Result of MinerU task " + task.taskId() + " is not ready yet");
            case 409 -> throw new MineruException.TaskFailed("MinerU reports that task " + task.taskId() + " failed");
            default -> throw httpError("result of task " + task.taskId(), response.statusCode(), "", true);
        };
    }

    /** Health of every configured base URL, for the actuator health indicator. */
    public Map<URI, Boolean> health() {
        Map<URI, Boolean> result = new LinkedHashMap<>();
        props.baseUrls().forEach(url -> result.put(url, isHealthy(url)));
        return result;
    }

    @Override
    @PreDestroy
    public void close() {
        http.close();
    }

    // ---------------------------------------------------------------- routing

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
            HttpResponse<Void> response = http.send(get(endpoint(base, "/health"), props.healthTimeout()), BodyHandlers.discarding());
            return response.statusCode() == 200;
        } catch (IOException e) {
            LOG.warn("MinerU at {} is not reachable: {}", base, e.toString());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ---------------------------------------------------------------- multipart body

    /**
     * Builds the multipart body as head + streamed file + tail. All three parts have known lengths,
     * so the request carries an exact Content-Length and the file is never loaded into memory.
     */
    private BodyPublisher multipartBody(String boundary, ParseSource source) {
        MineruProperties.ParseOptions options = props.parseOptions();
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("backend", options.backend());
        fields.put("parse_method", options.parseMethod());
        fields.put("lang_list", options.lang());
        fields.put("formula_enable", String.valueOf(options.formulaEnable()));
        fields.put("table_enable", String.valueOf(options.tableEnable()));
        fields.put("response_format_zip", "true");
        fields.put("return_md", "true");
        fields.put("return_images", "true");
        fields.put("return_content_list", "true"); // element types, pages, and positions for Phase 2
        fields.put("return_middle_json", "true");  // full layout detail for the Phase 2 output study
        fields.put("return_model_output", "false");
        fields.put("return_original_file", "false");

        StringBuilder head = new StringBuilder();
        fields.forEach((name, value) -> head
                .append("--").append(boundary).append(CRLF)
                .append("Content-Disposition: form-data; name=\"").append(name).append('"').append(CRLF)
                .append(CRLF)
                .append(value).append(CRLF));
        head.append("--").append(boundary).append(CRLF)
                .append("Content-Disposition: form-data; name=\"files\"; filename=\"")
                .append(safeFilename(source.filename())).append('"').append(CRLF)
                .append("Content-Type: ").append(source.contentType()).append(CRLF)
                .append(CRLF);
        String tail = CRLF + "--" + boundary + "--" + CRLF;

        return BodyPublishers.concat(
                BodyPublishers.ofByteArray(head.toString().getBytes(UTF_8)),
                // fromPublisher gives the stream a known length; ofInputStream alone reports unknown.
                BodyPublishers.fromPublisher(BodyPublishers.ofInputStream(source.opener()), source.contentLength()),
                BodyPublishers.ofByteArray(tail.getBytes(UTF_8)));
    }

    /** Keeps the Content-Disposition header plain ASCII so no quoting or encoding rules apply. */
    static String safeFilename(String filename) {
        String safe = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return safe.isBlank() ? "document" : safe;
    }

    // ---------------------------------------------------------------- HTTP helpers

    private <T> HttpResponse<T> send(HttpRequest request, BodyHandler<T> handler, String what) {
        try {
            return http.send(request, handler);
        } catch (IOException e) {
            // Includes connection refused, connection reset, and HttpTimeoutException.
            throw new MineruException.Unavailable("MinerU " + what + " failed: " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted during MinerU " + what);
        }
    }

    private static HttpRequest get(URI uri, Duration timeout) {
        return HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/json").GET().build();
    }

    /** Joins a base URL and a path. URI.resolve is not used because it drops the slash when the base has no path. */
    private static URI endpoint(URI base, String path) {
        return URI.create(base + path);
    }

    private static MineruException httpError(String what, int status, String body, boolean taskScoped) {
        String message = "MinerU " + what + " returned HTTP " + status + (body.isBlank() ? "" : ": " + abbreviate(body));
        if (status == 429 || status >= 500) {
            return new MineruException.Unavailable(message);
        }
        if (status == 404 && taskScoped) {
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
