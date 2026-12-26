package net.peaxy.gata.intake.rerank;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.security.access.PlatformOnly;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;

/**
 * Development endpoint: what the reranker gives for a query and passages, over the connection an
 * evaluation uses. Its time is the one a search would see from where GATA runs. Only created when
 * gata.llm.test-endpoints=true. Platform keys only.
 */
@RestController
@RequestMapping("/api/v1/llm-test")
@ConditionalOnBooleanProperty("gata.llm.test-endpoints")
public class RerankTestController {

    static final int MAX_PASSAGES = 200;

    public record RerankRequest(@Nullable String query, @Nullable List<String> passages) {
    }

    /** @param scores one per passage, in the order given */
    public record RerankResult(String model, List<Double> scores, long durationMs) {
    }

    private final RerankService rerank;

    public RerankTestController(RerankService rerank) {
        this.rerank = rerank;
    }

    @PlatformOnly
    @PostMapping("/rerank")
    public RerankResult rerank(@RequestBody RerankRequest request) {
        if (!rerank.enabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Reranking is switched off (RERANK_ENABLED)");
        }
        List<String> passages = request.passages();
        if (request.query() == null || request.query().isBlank() || passages == null || passages.isEmpty()
                || passages.size() > MAX_PASSAGES || passages.stream().anyMatch(Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "query and 1 to " + MAX_PASSAGES + " passages are required");
        }
        long start = System.nanoTime();
        List<Double> scores = rerank.scoreForEvaluation(request.query(), passages);
        return new RerankResult(rerank.model(), scores, (System.nanoTime() - start) / 1_000_000);
    }

    @ExceptionHandler(LlmException.class)
    ProblemDetail failed(LlmException e) {
        return ProblemDetail.forStatusAndDetail(switch (e) {
            case LlmException.Unavailable u -> HttpStatus.SERVICE_UNAVAILABLE;
            case LlmException.Rejected r -> HttpStatus.BAD_GATEWAY;
        }, e.getMessage());
    }
}
