package net.peaxy.gata.core.rerank;

import com.sun.net.httpserver.HttpServer;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The request and the reading of the answer, against a local server that answers as vLLM does. */
class VllmRerankerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AtomicReference<String> received = new AtomicReference<>();

    /** Scores the passages with a server that gives {@code answer} to every request. */
    private List<Double> score(int status, String answer, String query, String... passages) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/rerank", exchange -> {
                received.set(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                byte[] body = answer.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            try (VllmReranker reranker = new VllmReranker(new OpenAiCompatibleClient(new OpenAiCompatibleClient.Settings(
                    base, null, Duration.ofSeconds(2), Duration.ofSeconds(5), 0, Duration.ZERO), JSON), "reranker")) {
                return reranker.score(query, List.of(passages));
            } finally {
                server.stop(0);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void scoresComeBackInTheOrderOfThePassages() {
        // vLLM sorts by score and adds fields GATA does not read.
        List<Double> scores = score(200, """
                {"id": "rerank-1", "model": "reranker", "usage": {"total_tokens": 9}, "results": [
                  {"index": 1, "document": {"text": "b"}, "relevance_score": 0.98},
                  {"index": 2, "document": {"text": "c"}, "relevance_score": 0.4},
                  {"index": 0, "document": {"text": "a"}, "relevance_score": 0.01}]}""", " coolant? ", "a", "b", "c");

        assertEquals(List.of(0.01, 0.98, 0.4), scores);
        assertEquals("{\"model\":\"reranker\",\"query\":\"coolant?\",\"documents\":[\"a\",\"b\",\"c\"]}", received.get());
    }

    @Test
    void anIncompleteOrUnreadableAnswerIsRefused() {
        for (String answer : List.of("{\"results\": [{\"index\": 0, \"relevance_score\": 0.5}]}", "{}", "{\"results\": []}",
                "{\"results\": [{\"index\": 0, \"relevance_score\": 0.5}, {\"index\": 0, \"relevance_score\": 0.5}]}",
                "{\"results\": [{\"index\": 0, \"relevance_score\": 0.5}, {\"index\": 2, \"relevance_score\": 0.5}]}",
                "{\"results\": [{\"index\": 0, \"relevance_score\": 0.5}, {\"index\": 1}]}")) {
            assertThrows(LlmException.Rejected.class, () -> score(200, answer, "q", "a", "b"));
        }
    }

    @Test
    void httpErrorsKeepTheirMeaning() {
        assertThrows(LlmException.Unavailable.class, () -> score(503, "", "q", "a"));
        assertThrows(LlmException.Rejected.class, () -> score(400, "too long", "q", "a"));
    }

    @Test
    void aLongQueryIsCutAtAWord() {
        score(200, "{\"results\": [{\"index\": 0, \"relevance_score\": 0.5}]}", "torque ".repeat(400), "a");

        assertTrue(received.get().contains("torque\",\"documents\""), received.get());
        assertTrue(received.get().length() < VllmReranker.MAX_QUERY_CHARS + 100);
    }

    @Test
    void noPassagesMakeNoCall() {
        assertEquals(List.of(), score(500, "", "q"));
        assertEquals(null, received.get());
    }
}
