package net.peaxy.gata.chat.core.load;

import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** An OpenAI-compatible embedding server whose vectors the test chooses. */
public final class FakeEmbeddingServer implements AutoCloseable {

    private static final JsonMapper JSON = new JsonMapper();

    private final HttpServer server;
    /** The vector of each input; null answers 503, as a server that is starting does. */
    public volatile Function<String, float[]> vectors;

    public FakeEmbeddingServer(Function<String, float[]> vectors) throws IOException {
        this.vectors = vectors;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            List<Map<String, Object>> data = new ArrayList<>();
            boolean ready = true;
            for (JsonNode input : JSON.readTree(exchange.getRequestBody()).get("input")) {
                float[] vector = this.vectors.apply(input.asString());
                ready &= vector != null;
                data.add(Map.of("index", data.size(), "embedding", vector == null ? new float[0] : vector));
            }
            byte[] body = JSON.writeValueAsBytes(Map.of("data", data));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(ready ? 200 : 503, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    public URI url() {
        return URI.create("http://localhost:" + server.getAddress().getPort() + "/v1");
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
