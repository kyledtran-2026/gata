package net.peaxy.gata.intake.llm;

import com.sun.net.httpserver.HttpServer;
import net.peaxy.gata.core.llm.LlmCall;
import net.peaxy.gata.core.llm.LlmException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Every call is recorded as sent, and the record travels with the answer and with each kind of
 * failure. A stub server captures the body it received, so "as sent" is checked against the wire.
 */
class LlmServiceCallRecordTest {

    record Answer(List<String> items) {
    }

    private static final JsonSchema SCHEMA = new JsonSchema("answer", Map.of(
            "type", "object",
            "properties", Map.of("items", Map.of("type", "array", "items", Map.of("type", "string"))),
            "required", List.of("items")));

    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicReference<String> received = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply;
    private HttpServer server;
    private LlmService llm;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            received.set(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
            byte[] body = reply.getBytes(UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        // No retries, so a 503 answers at once; the client's retries have their own test.
        LlmProperties.ModelSettings settings = new LlmProperties.ModelSettings(base, "test-model", null, 0.4, 0.95,
                64, 0.05, 2048, null, Map.of(), 0, Duration.ofSeconds(2), Duration.ofMillis(10),
                Duration.ofSeconds(10), DataSize.ofMegabytes(20));
        LlmProperties props = mock(LlmProperties.class);
        when(props.chat()).thenReturn(settings);
        when(props.vision()).thenReturn(settings);
        llm = new LlmService(props, json);
    }

    @AfterEach
    void stop() {
        llm.close();
        server.stop(0);
    }

    private static String choice(String content, String reasoning, String finishReason) {
        return """
                {"choices":[{"index":0,"message":{"role":"assistant","content":%s,"reasoning_content":%s},
                  "finish_reason":"%s"}],
                 "usage":{"prompt_tokens":120,"completion_tokens":45}}
                """.formatted(quote(content), quote(reasoning), finishReason);
    }

    private static String quote(String s) {
        return JsonMapper.builder().build().writeValueAsString(s);
    }

    @Test
    void aGoodAnswerCarriesTheCallAsSent() {
        reply = choice("{\"items\":[\"How is the reservoir drained?\"]}", "thinking", "stop");

        LlmService.Completion<Answer> answer = llm.chatJsonCompletion("system", "user text", SCHEMA, Answer.class,
                LlmCallOptions.maxTokens(1024));

        LlmCall call = answer.call();
        assertNotNull(call);
        assertEquals(json.readTree(received.get()), call.request(), "recorded exactly as sent");
        assertEquals("/chat/completions", call.path());
        assertTrue(call.images().isEmpty());
        assertEquals("stop", call.response().finishReason());
        assertEquals(45, call.response().completionTokens());
        assertEquals("thinking", call.response().reasoningContent());
    }

    @Test
    void theRetrysSeedAndTemperatureAreInTheRecord() {
        reply = choice("{\"items\":[\"x\"]}", null, "stop");

        LlmCall call = llm.chatJsonCompletion("system", "user", SCHEMA, Answer.class,
                LlmCallOptions.maxTokens(3072).retry(42, 0.7)).call();

        assertEquals(42, call.request().get("seed").asInt());
        assertEquals(0.7, call.request().get("temperature").asDouble());
        assertEquals(3072, call.request().get("max_tokens").asInt());
    }

    @Test
    void aCutOffKeepsTheWholeOutput() {
        String loop = "the bolt, ".repeat(2_000);
        String reasoning = "Let me think. ".repeat(1_000);
        reply = choice(loop, reasoning, "length");

        LlmException.Truncated e = assertThrows(LlmException.Truncated.class,
                () -> llm.chatJsonCompletion("system", "user", SCHEMA, Answer.class, LlmCallOptions.maxTokens(1024)));

        LlmCall call = e.call();
        assertNotNull(call);
        assertEquals("length", call.response().finishReason());
        assertEquals(loop, call.response().content(), "not trimmed or cut: the end shows the loop");
        assertEquals(reasoning, call.response().reasoningContent());
        assertEquals(json.readTree(received.get()), call.request());
    }

    @Test
    void invalidJsonCarriesTheCallAndTheText() {
        reply = choice("{\"items\": [\"unterminated", null, "stop");

        LlmException.Rejected e = assertThrows(LlmException.Rejected.class,
                () -> llm.chatJsonCompletion("system", "user", SCHEMA, Answer.class, LlmCallOptions.DEFAULT));

        assertNotNull(e.call());
        assertEquals("{\"items\": [\"unterminated", e.call().response().content());
    }

    @Test
    void aServerErrorCarriesTheRequestAndNoResponse() {
        status = 503;
        reply = "{\"error\":\"overloaded\"}";

        LlmException.Unavailable e = assertThrows(LlmException.Unavailable.class,
                () -> llm.chatJsonCompletion("system", "user", SCHEMA, Answer.class, LlmCallOptions.DEFAULT));

        assertNotNull(e.call());
        assertNull(e.call().response());
        assertEquals(json.readTree(received.get()), e.call().request());
    }

    @Test
    void anImageIsSentInlineAndRecordedAsAPlaceholder() throws Exception {
        reply = choice("{\"items\":[\"A pump\"]}", null, "stop");
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4};
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png));

        LlmCall call = llm.describeImageJsonCompletion("system", "Describe it", png, "image/png", SCHEMA,
                Answer.class, LlmCallOptions.DEFAULT).call();

        assertTrue(received.get().contains("data:image/png;base64,"), "the server gets the image");
        String recorded = call.request().toString();
        assertFalse(recorded.contains("base64"), "the record holds no image data");
        assertTrue(recorded.contains("gata-image:sha256:" + digest), recorded);
        assertEquals(1, call.images().size());
        LlmCall.CapturedImage image = call.images().getFirst();
        assertEquals(digest, image.sha256());
        assertEquals("image/png", image.mimeType());
        assertEquals(png.length, image.bytes());

        JsonNode sent = json.readTree(received.get());
        JsonNode sentUrl = sent.get("messages").get(1).get("content").get(0).get("image_url").get("url");
        JsonNode recordedUrl = call.request().get("messages").get(1).get("content").get(0).get("image_url").get("url");
        assertInstanceOf(JsonNode.class, recordedUrl);
        assertEquals(image.placeholder(), recordedUrl.asString());
        assertTrue(sentUrl.asString().startsWith("data:image/png;base64,"));
    }

    @Test
    void attachKeepsTheFirstCallAndIgnoresNull() {
        reply = choice("{\"items\":[\"x\"]}", null, "stop");
        LlmCall first = llm.chatJsonCompletion("s", "u", SCHEMA, Answer.class, LlmCallOptions.DEFAULT).call();
        LlmCall second = llm.chatJsonCompletion("s", "v", SCHEMA, Answer.class, LlmCallOptions.DEFAULT).call();

        LlmException e = new LlmException.Rejected("test").attach(null).attach(first).attach(second);

        assertEquals(first, e.call());
    }
}
