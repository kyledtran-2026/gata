package net.peaxy.gata.chat.core.model;

import com.sun.net.httpserver.HttpServer;
import net.peaxy.gata.chat.core.model.ModelServerCheck.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static net.peaxy.gata.chat.core.model.ModelServer.Role.CHAT;
import static net.peaxy.gata.chat.core.model.ModelServer.Role.EMBEDDING;
import static org.assertj.core.api.Assertions.assertThat;

class ModelServerCheckTest {

    private final ModelServerCheck check = new ModelServerCheck(JsonMapper.builder().build(), Duration.ofSeconds(5));
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private HttpServer http;
    private URI url;
    private volatile int status = 200;

    @BeforeEach
    void start() throws IOException {
        http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        http.createContext("/v1/models", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = """
                    {"object":"list","data":[{"id":"gemma","owned_by":"x"},{"id":"qwen"}]}""".getBytes(UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        http.start();
        url = URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/v1");
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    @Test
    void servedModelHasNoProblem() {
        Result result = check.check(new ModelServer(CHAT, url, "gemma", "secret"));
        assertThat(result).isInstanceOf(Result.Served.class);
        assertThat(result.problem()).isNull();
        assertThat(authorization).hasValue("Bearer secret");
    }

    @Test
    void unlistedModelNamesWhatIsServed() {
        Result result = check.check(new ModelServer(EMBEDDING, url, "other", ""));
        assertThat(result).isInstanceOfSatisfying(Result.NotListed.class,
                r -> assertThat(r.available()).isEqualTo(List.of("gemma", "qwen")));
        assertThat(authorization).hasNullValue();
    }

    @Test
    void errorAndStoppedServerAreUnreachableAndHideTheKey() {
        status = 503;
        ModelServer server = new ModelServer(CHAT, url, "gemma", "secret");
        assertThat(check.check(server)).isInstanceOf(Result.Unreachable.class);
        http.stop(0);
        Result stopped = check.check(server);
        assertThat(stopped).isInstanceOf(Result.Unreachable.class);
        assertThat(stopped.problem()).contains("gemma").doesNotContain("secret");
    }
}
