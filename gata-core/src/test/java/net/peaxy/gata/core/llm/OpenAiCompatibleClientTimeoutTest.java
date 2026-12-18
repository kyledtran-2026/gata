package net.peaxy.gata.core.llm;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Error classification and retries against a local server; the JDK's HttpServer, so no extra dependency. */
class OpenAiCompatibleClientTimeoutTest {

    private static final String GATEWAY_PAGE = """
            <html>
            <head><title>504 Gateway Time-out</title></head>
            <body>
            <center><h1>504 Gateway Time-out</h1></center>
            </body>
            </html>
            """;

    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void serve(int status, Duration delay) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requests.incrementAndGet();
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = GATEWAY_PAGE.getBytes(UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    private OpenAiCompatibleClient client(Duration requestTimeout) {
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        return new OpenAiCompatibleClient(new OpenAiCompatibleClient.Settings(base, null, Duration.ofSeconds(2),
                requestTimeout, 2, Duration.ofMillis(10)), JsonMapper.builder().build());
    }

    @Test
    void aGateway504IsATimeoutAndIsNotRetried() throws IOException {
        serve(504, Duration.ZERO);
        try (OpenAiCompatibleClient client = client(Duration.ofSeconds(5))) {
            LlmException.TimedOut e = assertThrows(LlmException.TimedOut.class,
                    () -> client.post("/chat/completions", Map.of(), Map.class));

            assertEquals(1, requests.get(), "the same request would wait as long again");
            assertTrue(e.getMessage().contains("returned HTTP 504 after "), e.getMessage());
            assertFalse(e.getMessage().contains("\n"), "the HTML page is on one line");
        }
    }

    @Test
    void aSlowAnswerIsATimeout() throws IOException {
        serve(200, Duration.ofSeconds(2));
        try (OpenAiCompatibleClient client = client(Duration.ofMillis(300))) {
            assertThrows(LlmException.TimedOut.class, () -> client.post("/chat/completions", Map.of(), Map.class));
            assertEquals(1, requests.get());
        }
    }

    @Test
    void a503IsRetriedAndReportsTheTotal() throws IOException {
        serve(503, Duration.ZERO);
        try (OpenAiCompatibleClient client = client(Duration.ofSeconds(5))) {
            LlmException.Unavailable e = assertThrows(LlmException.Unavailable.class,
                    () -> client.post("/chat/completions", Map.of(), Map.class));

            assertFalse(e instanceof LlmException.TimedOut, "a server that refuses work is not a timeout");
            assertEquals(3, requests.get());
            assertTrue(e.getMessage().startsWith("3 tries over "), e.getMessage());
            assertTrue(e.getMessage().contains("returned HTTP 503 after "), e.getMessage());
        }
    }

    @Test
    void nothingListeningIsUnavailableNotATimeout() throws IOException {
        serve(200, Duration.ZERO);
        OpenAiCompatibleClient client = client(Duration.ofSeconds(5));
        server.stop(0);
        server = null;
        try (client) {
            LlmException.Unavailable e = assertThrows(LlmException.Unavailable.class,
                    () -> client.post("/chat/completions", Map.of(), Map.class));
            assertInstanceOf(LlmException.Unavailable.class, e);
            assertFalse(e instanceof LlmException.TimedOut);
        }
    }
}
