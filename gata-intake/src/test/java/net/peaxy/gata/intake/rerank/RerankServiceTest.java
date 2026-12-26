package net.peaxy.gata.intake.rerank;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.rerank.Reranker;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When searches use the reranker, and that an evaluation never goes on without it. */
class RerankServiceTest {

    private static final RerankProperties PROPS = props(true, "http://reranker:8791/v1");
    private static final Optional<List<Double>> SCORED = Optional.of(List.of(0.7, 0.7));
    private static final List<String> PASSAGES = List.of("a", "b");

    private final FakeServer server = new FakeServer();
    private final TestClock clock = new TestClock();
    private final RerankService service = new RerankService(PROPS, clock, server, server);

    private static RerankProperties props(boolean enabled, @Nullable String url) {
        return new RerankProperties(enabled, url == null ? null : URI.create(url), "reranker", " ", 50, Duration.ofSeconds(1),
                Duration.ofSeconds(2), Duration.ofSeconds(30), Duration.ofSeconds(30));
    }

    @Test
    void theFirstSearchProbesAndLaterOnesDoNot() {
        assertEquals(SCORED, service.scoreForSearch("q", PASSAGES));
        assertEquals(SCORED, service.scoreForSearch("q", PASSAGES));

        assertEquals(1, server.probes);
        assertEquals(2, server.searches);
    }

    @Test
    void aServerWithMeaninglessScoresIsNotUsed() {
        server.meaningless = true;

        assertEquals(Optional.empty(), service.scoreForSearch("q", PASSAGES));
        assertEquals(0, server.searches);
        assertTrue(service.check().orElseThrow().contains("chat template"));
    }

    @Test
    void anOutageCostsOneSearchAndTheServerIsProbedAgainAfterAWhile() {
        service.scoreForSearch("q", PASSAGES);
        server.failure = new LlmException.Unavailable("connection refused", null);

        assertEquals(Optional.empty(), service.scoreForSearch("q", PASSAGES));
        int calls = server.calls();
        assertEquals(Optional.empty(), service.scoreForSearch("q", PASSAGES));
        assertEquals(calls, server.calls(), "left alone meanwhile");

        server.failure = null;
        clock.now = clock.now.plusSeconds(31);
        assertEquals(SCORED, service.scoreForSearch("q", PASSAGES));
        assertEquals(2, server.probes);
    }

    @Test
    void aRefusedRequestDoesNotSwitchTheRerankerOff() {
        service.scoreForSearch("q", PASSAGES);
        server.failure = new LlmException.Rejected("too long");
        assertEquals(Optional.empty(), service.scoreForSearch("q", PASSAGES));

        server.failure = null;
        assertEquals(SCORED, service.scoreForSearch("q", PASSAGES));
        assertEquals(1, server.probes);
    }

    @Test
    void anEvaluationStopsInsteadOfFallingBack() {
        assertTrue(service.requireForEvaluation().passed());
        server.meaningless = true;
        assertThrows(IllegalStateException.class, service::requireForEvaluation);
        server.failure = new LlmException.Unavailable("connection refused", null);
        assertThrows(LlmException.Unavailable.class, () -> service.scoreForEvaluation("q", PASSAGES));
    }

    @Test
    void switchedOffItCallsNothing() {
        RerankService off = new RerankService(props(false, null), clock, null, null);

        assertFalse(off.enabled());
        assertEquals(Optional.empty(), off.scoreForSearch("q", PASSAGES));
        assertEquals(Optional.empty(), off.check());
        assertThrows(IllegalStateException.class, off::requireForEvaluation);
    }

    @Test
    void settingsThatCannotWorkStopStartup() {
        assertThrows(IllegalArgumentException.class, () -> props(true, null));
        assertThrows(IllegalArgumentException.class, () -> props(true, ""));
        assertThrows(IllegalArgumentException.class, () -> props(true, "http://reranker:8791/v1/rerank"));
        assertEquals(null, props(false, "").url());
    }

    private static final class FakeServer implements Reranker {

        private int probes;
        private int searches;
        private boolean meaningless;
        private @Nullable LlmException failure;

        int calls() {
            return probes + searches;
        }

        @Override
        public List<Double> score(String query, List<String> passages) {
            boolean probe = query.contains("PX-9");
            if (probe) {
                probes++;
            } else {
                searches++;
            }
            if (failure != null) {
                throw failure;
            }
            return passages.stream().map(p -> !probe ? 0.7 : meaningless ? 0.5 : p.contains("PX-9") ? 1.0 : 0.0).toList();
        }
    }

    private static final class TestClock extends Clock {

        private Instant now = Instant.parse("2026-12-25T12:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
