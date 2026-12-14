package net.peaxy.gata.intake.mineru;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The MinerU 4 Tasks API as GATA uses it (one file per task), and the rules for reading it. Pure,
 * so the protocol rules are unit tested without a server.
 *
 * <p>The flow: {@code POST /v1/tasks} with a JSON manifest; {@code PUT} the file's bytes to the
 * returned upload URL; poll {@code GET /v1/tasks/{id}}; download the file's {@code result_url}, a
 * ZIP of {@code markdown.md}, {@code middle_json.json}, {@code structured_content.json} and
 * {@code images/}.
 *
 * <p>Unknown fields are ignored, so fields a newer MinerU adds do not break parsing.
 */
final class MineruApi {

    /** The task id and every response field GATA reads; snake_case as MinerU sends it. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record CreatedTask(@JsonProperty("task_id") @Nullable String taskId, @Nullable List<CreatedFile> files) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CreatedFile(@JsonProperty("file_id") @Nullable String fileId, @Nullable String status,
                       @Nullable Upload upload) {
    }

    /** Where to PUT the bytes; the headers (Content-Type) must be sent as given. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Upload(@Nullable String url, @Nullable Map<String, String> headers) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TaskDetail(@JsonProperty("task_id") @Nullable String taskId, @Nullable String status,
                      @Nullable List<FileDetail> files, @Nullable ErrorDetail error) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record FileDetail(@JsonProperty("file_id") @Nullable String fileId, @Nullable String status,
                      @Nullable FileParse parse, @JsonProperty("result_url") @Nullable String resultUrl,
                      @Nullable ErrorDetail error) {
    }

    /** MinerU's error object, in a file entry and in the body of an error response. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorDetail(@Nullable String code, @Nullable String message) {
    }

    /** What actually parsed the file: Office and HTML files report flash whatever was requested. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record FileParse(@Nullable String tier, @JsonProperty("duration_ms") @Nullable Long durationMs,
                     @JsonProperty("parser_version") @Nullable String parserVersion) {
    }

    /** Headers the JDK HTTP client sets itself and refuses to take from a caller. */
    static final Set<String> RESTRICTED_HEADERS = Set.of("connection", "content-length", "expect", "host", "upgrade");

    /** The route MinerU's own paths start with. */
    static final String API_ROOT = "/v1/";

    private MineruApi() {
    }

    /**
     * The URL to call for a URL MinerU reported (upload URL, result URL): its path and query under
     * the configured base URL.
     *
     * <p>MinerU builds these from its own listening address, which is {@code 0.0.0.0} or a
     * container name when it runs in Docker, so the host it reports is not one GATA can always
     * reach. Everything from {@code /v1/} on is kept, query (download signature) included, and
     * put under the base URL, which keeps a reverse-proxy prefix in the base.
     */
    static URI rebase(URI base, String reported) {
        URI r;
        try {
            r = URI.create(reported.strip());
        } catch (IllegalArgumentException e) {
            throw new MineruException.Protocol("MinerU reported an invalid URL: " + reported);
        }
        String path = r.getRawPath() == null ? "" : r.getRawPath();
        int root = path.indexOf(API_ROOT);
        if (root < 0) {
            throw new MineruException.Protocol("MinerU reported a URL outside " + API_ROOT + ": " + reported);
        }
        String query = r.getRawQuery() == null ? "" : "?" + r.getRawQuery();
        return URI.create(base + path.substring(root) + query);
    }

    /** The task's one file; a response without it is a protocol error, not a parse failure. */
    static FileDetail onlyFile(TaskDetail detail, String taskId) {
        if (detail.files() == null || detail.files().size() != 1) {
            throw new MineruException.Protocol("MinerU task " + taskId + " does not have exactly one file");
        }
        return detail.files().getFirst();
    }

    /** An error as "code: message", whichever parts MinerU sent. */
    static String errorText(@Nullable ErrorDetail error) {
        if (error == null) {
            return "no reason given";
        }
        String code = error.code() == null || error.code().isBlank() ? null : error.code();
        String message = error.message() == null || error.message().isBlank() ? null : error.message();
        if (code != null && message != null) {
            return code + ": " + message;
        }
        return message != null ? message : code != null ? code : "no reason given";
    }
}
