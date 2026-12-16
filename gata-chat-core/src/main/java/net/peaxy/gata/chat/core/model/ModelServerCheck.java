package net.peaxy.gata.chat.core.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

/**
 * Asks each model server which models it serves ({@code GET /models}) and compares the answer with
 * the configured name, so a wrong URL, a stopped server or an unknown model shows up at startup
 * instead of as failed questions.
 *
 * <p>A served name does not prove which weights run behind it. The identity of the embedding model
 * is checked by a release's canaries when the release is loaded.
 */
public final class ModelServerCheck {

    /** What one server answered. */
    public sealed interface Result {

        ModelServer server();

        record Served(ModelServer server) implements Result {
        }

        record NotListed(ModelServer server, List<String> available) implements Result {
        }

        record Unreachable(ModelServer server, String reason) implements Result {
        }

        /** What is wrong, for a log line or an error message; null when the model is served. */
        default @Nullable String problem() {
            return switch (this) {
                case Served s -> null;
                case NotListed n -> "%s is not listed by the server; it serves %s".formatted(n.server(), n.available());
                case Unreachable u -> "%s cannot be reached: %s".formatted(u.server(), u.reason());
            };
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ModelList(@Nullable List<Entry> data) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Entry(@Nullable String id) {
        }

        List<String> ids() {
            return data == null ? List.of()
                    : data.stream().map(Entry::id).filter(id -> id != null && !id.isBlank()).toList();
        }
    }

    private final JsonMapper json;
    private final Duration timeout;

    /** @param timeout limit for each server, so it bounds how much a stopped server delays startup */
    public ModelServerCheck(JsonMapper json, Duration timeout) {
        this.json = json;
        this.timeout = timeout;
    }

    /** One request without retries: a retry loop would only delay the answer. */
    public Result check(ModelServer server) {
        var settings = new OpenAiCompatibleClient.Settings(server.url(), server.apiKey(), timeout, timeout, 0, Duration.ZERO);
        try (var client = new OpenAiCompatibleClient(settings, json)) {
            List<String> available = client.get("/models", timeout, ModelList.class).ids();
            return available.contains(server.model())
                    ? new Result.Served(server)
                    : new Result.NotListed(server, available);
        } catch (LlmException e) {
            return new Result.Unreachable(server, String.valueOf(e.getMessage()));
        }
    }
}
