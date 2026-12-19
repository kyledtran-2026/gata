package net.peaxy.gata.intake.llm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.annotation.PreDestroy;
import net.peaxy.gata.core.llm.LlmCall.CallResponse;
import net.peaxy.gata.core.llm.LlmCall.CapturedImage;
import net.peaxy.gata.core.llm.LlmCall;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import net.peaxy.gata.core.util.Durations;
import net.peaxy.gata.core.util.Hashes;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

/**
 * Chat and vision calls to OpenAI-compatible servers (/chat/completions). No framework: requests
 * and responses are plain records serialized with Jackson.
 *
 * <p>Every method returns usable content or throws {@link LlmException}; it never returns a
 * placeholder, so nothing like "Empty response" can end up stored as a summary. Output cut off at
 * max-tokens is {@link LlmException.Truncated}.
 *
 * <p>The request body is built as a map, not a record, so that optional sampling fields are left
 * out when unset (the server default applies) and {@code extra-params} are added as they are.
 *
 * <p><b>Recorded calls.</b> Every call is recorded as an {@link LlmCall}: the body as sent and the
 * first choice as returned. A failure carries it ({@link LlmException#call()}), and so does a
 * {@link Completion}, because some failures are only found after a good call (an answer with no
 * usable question). Inline images are replaced by placeholders in the recorded body.
 *
 * <p><b>Concurrency.</b> Every request waits for a permit of its server in {@link ModelServerLimiter},
 * so the server never gets more than {@code max-concurrent-calls} requests from this instance, whoever
 * sends them. A caller that works through items holds one permit for an item with
 * {@link #withPermit}: its retry is not queued behind other items, and the item's time starts when it
 * got the permit. The recorded call's duration is the exchange alone, never time spent waiting.
 */
@Service
@EnableConfigurationProperties({LlmProperties.class, LlmChatProperties.class, LlmVisionProperties.class})
public class LlmService implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(LlmService.class);

    static final String PATH = "/chat/completions";

    // ---------------------------------------------------------------- wire format

    /** {@code content} is a String, or a list of parts for images. */
    record Message(String role, Object content) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ChatResponse(List<Choice> choices, Usage usage) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Choice(int index, ResponseMessage message, @JsonProperty("finish_reason") String finishReason) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ResponseMessage(String role, String content,
                           @JsonProperty("reasoning_content") @Nullable String reasoningContent) {
    }

    /** {@code GET /models}: the OpenAI list format, which vLLM, llama-swap, and llama.cpp server all return. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ModelsResponse(List<ModelEntry> data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ModelEntry(String id, @JsonProperty("owned_by") String ownedBy) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Usage(@JsonProperty("prompt_tokens") int promptTokens,
                 @JsonProperty("completion_tokens") int completionTokens) {
    }

    /**
     * A parsed answer with what it cost, for callers that record or report the cost per item.
     *
     * @param promptTokens   tokens of the request, when the server reported usage
     * @param outputTokens   tokens generated, reasoning included, when the server reported usage
     * @param reasoningChars length of the reasoning the server returned apart from the answer; 0 when
     *                       the model did not reason or the server folds reasoning into nothing
     * @param call           the call as made, for a failure found in the parsed answer; null only in
     *                       tests that build a Completion by hand
     */
    public record Completion<T>(T value, @Nullable Integer promptTokens, @Nullable Integer outputTokens,
                                int reasoningChars, @Nullable LlmCall call) {

        /** For tests that build an answer without a call. */
        public Completion(T value, @Nullable Integer promptTokens, @Nullable Integer outputTokens, int reasoningChars) {
            this(value, promptTokens, outputTokens, reasoningChars, null);
        }
    }

    /** What one call returned, before the content is parsed. */
    private record Raw(String content, @Nullable Usage usage, int reasoningChars, LlmCall call) {
    }

    /**
     * Messages as sent, and as recorded: the same, except that each inline image is a placeholder
     * in the recorded copy. Building both up front costs one digest per image, and spares walking
     * the body afterwards to find the data URLs again.
     */
    private record Prompt(List<Message> sent, List<Message> recorded, List<CapturedImage> images) {

        static Prompt text(List<Message> messages) {
            return new Prompt(messages, messages, List.of());
        }
    }

    // ---------------------------------------------------------------- service

    private final LlmProperties.ModelSettings chatSettings;
    private final LlmProperties.ModelSettings visionSettings;
    private final OpenAiCompatibleClient chatClient;
    private final OpenAiCompatibleClient visionClient;
    private final ModelServerLimiter limiter;
    private final JsonMapper json;

    @Autowired
    public LlmService(LlmProperties props, JsonMapper json, ModelServerLimiter limiter) {
        this.chatSettings = props.chat();
        this.visionSettings = props.vision();
        this.json = json;
        this.limiter = limiter;
        this.chatClient = new OpenAiCompatibleClient(chatSettings.clientSettings(), json);
        this.visionClient = new OpenAiCompatibleClient(visionSettings.clientSettings(), json);
    }

    /** A service with its own limiter from the settings, for code that builds one by hand (tests). */
    public LlmService(LlmProperties props, JsonMapper json) {
        this(props, json, new ModelServerLimiter(props));
    }

    /** Text in, text out, with the chat model. */
    public String chat(String systemPrompt, String userMessage) {
        return call(chatClient, chatSettings, Prompt.text(messages(systemPrompt, userMessage)), null,
                LlmCallOptions.DEFAULT).content();
    }

    /**
     * Text in, JSON out, with the chat model. The server constrains generation to the schema, and
     * the result is parsed into {@code type} (typically a record).
     */
    public <T> T chatJson(String systemPrompt, String userMessage, JsonSchema schema, Class<T> type) {
        return chatJson(systemPrompt, userMessage, schema, type, LlmCallOptions.DEFAULT);
    }

    /** {@link #chatJson(String, String, JsonSchema, Class)} with per-call options. */
    public <T> T chatJson(String systemPrompt, String userMessage, JsonSchema schema, Class<T> type,
                          LlmCallOptions options) {
        return chatJsonCompletion(systemPrompt, userMessage, schema, type, options).value();
    }

    /**
     * {@link #chatJson(String, String, JsonSchema, Class, LlmCallOptions)}, returning the tokens the
     * call used, how much reasoning the model wrote, and the call itself, for callers that report
     * cost per item or record a failure found in the answer.
     */
    public <T> Completion<T> chatJsonCompletion(String systemPrompt, String userMessage, JsonSchema schema,
                                                Class<T> type, LlmCallOptions options) {
        Raw raw = call(chatClient, chatSettings, Prompt.text(messages(systemPrompt, userMessage)),
                schema.toResponseFormat(), options);
        return completion(raw, parseJson(raw, type));
    }

    /**
     * Image and prompt in, text out, with the vision model. The image is sent inline as a base64
     * data URL, so the model server never needs network access to fetch it.
     */
    public String describeImage(String systemPrompt, String userPrompt, byte[] image, String mimeType) {
        return call(visionClient, visionSettings, imagePrompt(systemPrompt, userPrompt, image, mimeType), null,
                LlmCallOptions.DEFAULT).content();
    }

    /**
     * Image and prompt in, JSON out, with the vision model. Same request as
     * {@link #describeImage}, plus a response schema the server enforces while generating.
     */
    public <T> T describeImageJson(String systemPrompt, String userPrompt, byte[] image, String mimeType,
                                   JsonSchema schema, Class<T> type) {
        return describeImageJson(systemPrompt, userPrompt, image, mimeType, schema, type, LlmCallOptions.DEFAULT);
    }

    /** {@link #describeImageJson(String, String, byte[], String, JsonSchema, Class)} with per-call options. */
    public <T> T describeImageJson(String systemPrompt, String userPrompt, byte[] image, String mimeType,
                                   JsonSchema schema, Class<T> type, LlmCallOptions options) {
        return describeImageJsonCompletion(systemPrompt, userPrompt, image, mimeType, schema, type, options).value();
    }

    /**
     * {@link #describeImageJson(String, String, byte[], String, JsonSchema, Class, LlmCallOptions)},
     * returning what the call cost and the call itself, as {@link #chatJsonCompletion} does.
     */
    public <T> Completion<T> describeImageJsonCompletion(String systemPrompt, String userPrompt, byte[] image,
                                                         String mimeType, JsonSchema schema, Class<T> type,
                                                         LlmCallOptions options) {
        Raw raw = call(visionClient, visionSettings, imagePrompt(systemPrompt, userPrompt, image, mimeType),
                schema.toResponseFormat(), options);
        return completion(raw, parseJson(raw, type));
    }

    /**
     * Runs {@code work} holding one permit of the server configured for {@code role}. The calls
     * {@code work} makes to that server take no further permit, so a first call and its retry go
     * one after the other, and {@code work} can time itself from the start without counting the wait.
     *
     * <p>For callers that work through items: an image, a table page, a chunk. A single call needs
     * none of this; every call already waits for its permit.
     *
     * @throws CancellationException when the thread is interrupted while waiting for the permit
     * @throws IllegalStateException when {@code work} calls a different server (see {@link ModelServerLimiter})
     */
    public <T> T withPermit(Role role, Supplier<T> work) {
        return limiter.call(serverUrl(role), work);
    }

    /** Chat model name, recorded with each table description so a model change can be detected. */
    public String chatModel() {
        return chatSettings.model();
    }

    /** Vision model name, recorded with each description so a model change can be detected. */
    public String visionModel() {
        return visionSettings.model();
    }

    /** Which configured model a check is about. */
    public enum Role { CHAT, VISION }

    /**
     * What a model server offers, from {@code GET /models}.
     *
     * @param configured the model name GATA sends in requests for this role
     * @param available  model ids the server lists, in its order
     */
    public record ModelList(Role role, URI server, String configured, List<String> available) {

        /** Whether the server lists the configured model; a request for an unlisted one is usually rejected. */
        public boolean configuredAvailable() {
            return available.contains(configured);
        }
    }

    /** Base URL of the server configured for {@code role}. */
    public URI serverUrl(Role role) {
        return (role == Role.CHAT ? chatClient : visionClient).baseUrl();
    }

    /** Model name GATA sends for {@code role}. */
    public String configuredModel(Role role) {
        return role == Role.CHAT ? chatSettings.model() : visionSettings.model();
    }

    /**
     * Lists the models of the server configured for {@code role}, in one request without retries.
     * Takes no permit: it is a probe of whether the server answers, and must answer while the
     * permits are held by long generations.
     *
     * @throws LlmException when the server cannot be reached or answers with an error
     */
    public ModelList listModels(Role role, Duration timeout) {
        OpenAiCompatibleClient client = role == Role.CHAT ? chatClient : visionClient;
        String configured = role == Role.CHAT ? chatSettings.model() : visionSettings.model();
        ModelsResponse response = client.get("/models", timeout, ModelsResponse.class);
        List<String> ids = response.data() == null ? List.of()
                : response.data().stream().map(ModelEntry::id).filter(id -> id != null && !id.isBlank()).toList();
        return new ModelList(role, client.baseUrl(), configured, ids);
    }

    @Override
    @PreDestroy
    public void close() {
        chatClient.close();
        visionClient.close();
    }

    // ---------------------------------------------------------------- internals

    private static List<Message> messages(String systemPrompt, String userMessage) {
        if (userMessage == null || userMessage.isBlank()) {
            throw new IllegalArgumentException("userMessage is blank");
        }
        return systemPrompt == null || systemPrompt.isBlank()
                ? List.of(new Message("user", userMessage))
                : List.of(new Message("system", systemPrompt), new Message("user", userMessage));
    }

    private Prompt imagePrompt(String systemPrompt, String userPrompt, byte[] image, String mimeType) {
        if (mimeType == null || !mimeType.startsWith("image/")) {
            throw new IllegalArgumentException("Not an image content type: " + mimeType);
        }
        if (image.length == 0 || image.length > visionSettings.maxImageSize().toBytes()) {
            throw new IllegalArgumentException("Image size " + image.length + " bytes is outside 1.."
                    + visionSettings.maxImageSize().toBytes());
        }
        if (userPrompt == null || userPrompt.isBlank()) {
            throw new IllegalArgumentException("userPrompt is blank");
        }
        String dataUrl = "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(image);
        CapturedImage captured = CapturedImage.of(Hashes.sha256Hex(image), mimeType, image.length);
        return new Prompt(imageMessages(systemPrompt, userPrompt, dataUrl),
                imageMessages(systemPrompt, userPrompt, captured.placeholder()), List.of(captured));
    }

    private static List<Message> imageMessages(String systemPrompt, String userPrompt, String imageUrl) {
        // Image first, then the instruction: the usual order for vision models.
        List<Map<String, Object>> parts = List.of(
                Map.of("type", "image_url", "image_url", Map.of("url", imageUrl)),
                Map.of("type", "text", "text", userPrompt));
        List<Message> messages = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(new Message("system", systemPrompt));
        }
        messages.add(new Message("user", parts));
        return messages;
    }

    /**
     * Builds the request outside the permit (base64 and the recorded copy take a moment for a large
     * image), then sends it holding one.
     */
    private Raw call(OpenAiCompatibleClient client, LlmProperties.ModelSettings s, Prompt prompt,
                     @Nullable Map<String, Object> responseFormat, LlmCallOptions options) {
        int maxTokens = options.maxTokens() != null ? options.maxTokens() : s.maxTokens();
        Map<String, Object> body = requestBody(s, prompt.sent(), responseFormat, options);
        // The record is made from the same settings and options, so it differs from what is sent
        // only in the image placeholders. Built before sending: the body map is not touched again.
        JsonNode recorded = json.valueToTree(prompt.images().isEmpty() ? body
                : requestBody(s, prompt.recorded(), responseFormat, options));
        return limiter.call(client.baseUrl(), () -> send(client, s, prompt, body, recorded, maxTokens));
    }

    /** One exchange, timed from when it holds the permit, so the recorded duration is the server's time. */
    private Raw send(OpenAiCompatibleClient client, LlmProperties.ModelSettings s, Prompt prompt,
                     Map<String, Object> body, JsonNode recorded, int maxTokens) {
        long start = System.nanoTime();
        ChatResponse response;
        try {
            response = client.post(PATH, body, ChatResponse.class);
        } catch (LlmException e) {
            // Nothing came back (timeout, connection error, HTTP error); the error says why.
            throw e.attach(new LlmCall(client.baseUrl(), PATH, recorded, prompt.images(), null,
                    Durations.since(start)));
        }

        Choice choice = response.choices() == null || response.choices().isEmpty() ? null : response.choices().getFirst();
        ResponseMessage message = choice == null ? null : choice.message();
        Usage usage = response.usage();
        LlmCall call = new LlmCall(client.baseUrl(), PATH, recorded, prompt.images(), new CallResponse(
                choice == null ? null : choice.finishReason(),
                usage == null ? null : usage.promptTokens(),
                usage == null ? null : usage.completionTokens(),
                message == null ? null : message.content(),
                message == null ? null : message.reasoningContent()), Durations.since(start));

        if (message == null) {
            throw new LlmException.Rejected("Model " + s.model() + " returned no choices").attach(call);
        }
        // "length" means the output hit max_tokens: the text is incomplete and must not be stored.
        if ("length".equals(choice.finishReason())) {
            throw new LlmException.Truncated("Model %s output was cut off at max-tokens (%d): %s"
                    .formatted(s.model(), maxTokens, truncationShape(message)),
                    usage == null ? null : usage.completionTokens()).attach(call);
        }
        String content = message.content();
        if (content == null || content.isBlank()) {
            throw new LlmException.Rejected("Model " + s.model() + " returned empty content (finish_reason="
                    + choice.finishReason() + ")").attach(call);
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("{} answered in {} ({} prompt, {} completion tokens)", s.model(),
                    Durations.human(call.duration()),
                    usage == null ? "?" : usage.promptTokens(),
                    usage == null ? "?" : usage.completionTokens());
        }
        String reasoning = message.reasoningContent();
        return new Raw(content.strip(), usage, reasoning == null ? 0 : reasoning.length(), call);
    }

    private static <T> Completion<T> completion(Raw raw, T value) {
        return new Completion<>(value, raw.usage() == null ? null : raw.usage().promptTokens(),
                raw.usage() == null ? null : raw.usage().completionTokens(), raw.reasoningChars(), raw.call());
    }

    /**
     * The /chat/completions body: model settings, then the call's options over them, then the
     * model's extra-params. Unset optional fields are left out.
     */
    static Map<String, Object> requestBody(LlmProperties.ModelSettings s, List<Message> messages,
                                           @Nullable Map<String, Object> responseFormat, LlmCallOptions options) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", s.model());
        body.put("messages", messages);
        body.put("temperature", options.minTemperature() == null ? s.temperature()
                : Math.max(s.temperature(), options.minTemperature()));
        putIfSet(body, "top_p", s.topP());
        putIfSet(body, "top_k", s.topK());
        putIfSet(body, "min_p", s.minP());
        body.put("max_tokens", options.maxTokens() != null ? options.maxTokens() : s.maxTokens());
        putIfSet(body, "seed", options.seed() != null ? options.seed() : s.seed());
        putIfSet(body, "response_format", responseFormat);
        s.extraParams().forEach(body::putIfAbsent); // never overrides a field GATA sets itself
        return body;
    }

    private static void putIfSet(Map<String, Object> body, String key, @Nullable Object value) {
        if (value != null) {
            body.put(key, value);
        }
    }

    /**
     * What filled a cut-off output: thinking, which the response schema does not constrain, or the
     * answer itself, and how the answer ends, so a repetition loop or a run of escapes shows in the error.
     */
    static String truncationShape(@Nullable ResponseMessage m) {
        if (m == null) {
            return "no message";
        }
        int reasoning = m.reasoningContent() == null ? 0 : m.reasoningContent().length();
        String content = m.content() == null ? "" : m.content();
        String tail = content.substring(Math.max(0, content.length() - 120)).replace('\n', ' ');
        return "reasoning %d chars, content %d chars, ending \"%s\"".formatted(reasoning, content.length(), tail);
    }

    private <T> T parseJson(Raw raw, Class<T> type) {
        // Servers enforce the schema, but some models still wrap JSON in a markdown fence.
        String body = raw.content();
        if (body.startsWith("```")) {
            body = body.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "");
        }
        try {
            return json.readValue(body, type);
        } catch (JacksonException e) {
            throw new LlmException.Rejected("Model output is not valid " + type.getSimpleName() + " JSON: "
                    + OpenAiCompatibleClient.abbreviate(raw.content()), e).attach(raw.call());
        }
    }
}
