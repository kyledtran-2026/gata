package local.kdt.gata.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * JSON POSTs to an OpenAI-compatible server (vLLM, llama-swap, llama.cpp server, OpenAI) with
 * retries and error classification. Shared by LlmService and EmbeddingService.
 */
public final class OpenAiCompatibleClient implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(OpenAiCompatibleClient.class);

    /**
     * @param baseUrl    including /v1, for example http://localhost:8789/v1
     * @param apiKey     sent as a Bearer token when not null
     * @param maxRetries retries after the first attempt, for connection errors, 429, and 5xx only
     */
    public record Settings(URI baseUrl, String apiKey, Duration connectTimeout, Duration requestTimeout,
                           int maxRetries, Duration retryBackoff) {
        public Settings {
            Objects.requireNonNull(baseUrl, "baseUrl");
            String s = baseUrl.toString();
            baseUrl = s.endsWith("/") ? URI.create(s.substring(0, s.length() - 1)) : baseUrl;
        }
    }

    private final Settings settings;
    private final JsonMapper json;
    private final HttpClient http;

    public OpenAiCompatibleClient(Settings settings, JsonMapper json) {
        this.settings = settings;
        this.json = json;
        // HTTP/1.1: avoids the JDK client's h2c upgrade headers, which Python servers handle poorly.
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(settings.connectTimeout())
                .build();
    }

    /** Serializes {@code body}, POSTs it to {@code baseUrl + path}, and parses the response as {@code responseType}. */
    public <T> T post(String path, Object body, Class<T> responseType) {
        String payload = json.writeValueAsString(body);
        for (int attempt = 1; ; attempt++) {
            try {
                return postOnce(path, payload, responseType);
            } catch (LlmException.Unavailable e) {
                if (attempt > settings.maxRetries()) {
                    throw e;
                }
                LOG.warn("{}{} attempt {} failed, retrying: {}", settings.baseUrl(), path, attempt, e.getMessage());
                sleep(settings.retryBackoff().multipliedBy(attempt));
            }
        }
    }

    public JsonMapper json() {
        return json;
    }

    @Override
    public void close() {
        http.close();
    }

    private <T> T postOnce(String path, String payload, Class<T> responseType) {
        URI uri = URI.create(settings.baseUrl() + path);
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(settings.requestTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, UTF_8));
        if (settings.apiKey() != null) {
            request.header("Authorization", "Bearer " + settings.apiKey());
        }

        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
        } catch (IOException e) {
            throw new LlmException.Unavailable("Model server " + uri + " failed: " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while calling " + uri);
        }

        int status = response.statusCode();
        if (status == 429 || status >= 500) {
            throw new LlmException.Unavailable(uri + " returned HTTP " + status + ": " + abbreviate(response.body()), null);
        }
        if (status != 200) {
            throw new LlmException.Rejected(uri + " returned HTTP " + status + ": " + abbreviate(response.body()));
        }
        try {
            return json.readValue(response.body(), responseType);
        } catch (JacksonException e) {
            throw new LlmException.Rejected("Unreadable response from " + uri + ": " + abbreviate(response.body()), e);
        }
    }

    static String abbreviate(String s) {
        return s == null ? "" : s.length() <= 500 ? s : s.substring(0, 500) + "...";
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting to retry");
        }
    }
}
