package net.peaxy.gata.intake.rerank;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import net.peaxy.gata.core.rerank.RerankProbe;
import net.peaxy.gata.core.rerank.Reranker;
import net.peaxy.gata.core.rerank.VllmReranker;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The configured reranker, for searches and for evaluations, which need opposite things when it fails:
 * a search answers in the fused order, an evaluation stops, so that a report never mixes both.
 *
 * <p><b>Searches</b> use the server only after {@link RerankProbe} passed. A server that does not
 * answer is left alone for {@code gata.llm.rerank.retry-interval}, so an outage costs one search its
 * timeout and not every search, and is probed again before it is used: it may come back with other
 * settings. One thread probes; searches meanwhile keep the fused order instead of waiting.
 */
@Service
@EnableConfigurationProperties(RerankProperties.class)
public class RerankService implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(RerankService.class);

    /** What is known about the server. */
    private sealed interface State {

        record Ready() implements State {
        }

        /** Not used before {@code retryAt}, and then only after a passed probe. */
        record Unusable(Instant retryAt) implements State {
        }
    }

    private final RerankProperties props;
    private final Clock clock;
    private final @Nullable Reranker search;
    private final @Nullable Reranker evaluation;
    private final ReentrantLock probing = new ReentrantLock();
    private volatile State state = new State.Unusable(Instant.MIN);

    @Autowired
    public RerankService(RerankProperties props, JsonMapper json) {
        this(props, Clock.systemUTC(),
                props.enabled() ? new VllmReranker(new OpenAiCompatibleClient(props.searchClient(), json), props.model()) : null,
                props.enabled() ? new VllmReranker(new OpenAiCompatibleClient(props.evaluationClient(), json), props.model()) : null);
    }

    /** For tests, with rerankers of their own; both null when switched off. */
    RerankService(RerankProperties props, Clock clock, @Nullable Reranker search, @Nullable Reranker evaluation) {
        this.props = props;
        this.clock = clock;
        this.search = search;
        this.evaluation = evaluation;
    }

    public boolean enabled() {
        return search != null;
    }

    /** Fused candidates a search reranks. */
    public int candidates() {
        return props.candidates();
    }

    public String model() {
        return props.model();
    }

    /**
     * Scores for a search, one per passage; empty when switched off or when the server gives none. The
     * search then keeps the fused order. Never throws for a server's failure.
     */
    public Optional<List<Double>> scoreForSearch(String query, List<String> passages) {
        if (search == null || passages.isEmpty() || !usable(search)) {
            return Optional.empty();
        }
        try {
            return Optional.of(search.score(query, passages));
        } catch (LlmException.Unavailable down) {
            unusable("did not answer a search: " + down.getMessage());
            return Optional.empty();
        } catch (LlmException.Rejected refused) {
            // This request's problem, such as a passage too long: the next search may be fine.
            LOG.warn("Reranker refused a search, which keeps the fused order: {}", refused.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Scores for an evaluation. Call {@link #requireForEvaluation} once before the first question.
     *
     * @throws LlmException when the server fails; the evaluation must stop
     */
    public List<Double> scoreForEvaluation(String query, List<String> passages) {
        return evaluationReranker().score(query, passages);
    }

    /**
     * Probes the server for an evaluation, whatever searches know about it.
     *
     * @throws IllegalStateException when switched off, or when the scores mean nothing
     * @throws LlmException          when the server fails
     */
    public RerankProbe requireForEvaluation() {
        RerankProbe probe = RerankProbe.of(evaluationReranker());
        if (!probe.passed()) {
            throw new IllegalStateException(meaningless(probe));
        }
        return probe;
    }

    /**
     * Probes the server and remembers the result for searches.
     *
     * @return what is wrong; empty when the server can be used, or reranking is switched off
     */
    Optional<String> check() {
        if (search == null) {
            return Optional.empty();
        }
        String problem;
        try {
            RerankProbe probe = RerankProbe.of(search);
            if (probe.passed()) {
                state = new State.Ready();
                LOG.info("Reranker {} at {} ready (right passage {}, wrong passage {}); searches rerank {} candidates",
                        props.model(), props.url(), probe.right(), probe.wrong(), props.candidates());
                return Optional.empty();
            }
            problem = meaningless(probe);
        } catch (LlmException e) {
            problem = "Reranker " + props.model() + " at " + props.url() + " cannot be used: " + e.getMessage();
        }
        unusable(problem);
        return Optional.of(problem);
    }

    private boolean usable(Reranker reranker) {
        return switch (state) {
            case State.Ready r -> true;
            case State.Unusable u -> {
                if (clock.instant().isBefore(u.retryAt()) || !probing.tryLock()) {
                    yield false;
                }
                try {
                    // Another thread may have probed between reading the state and taking the lock.
                    yield state == u ? check().isEmpty() : state instanceof State.Ready;
                } finally {
                    probing.unlock();
                }
            }
        };
    }

    private void unusable(String why) {
        state = new State.Unusable(clock.instant().plus(props.retryInterval()));
        LOG.warn("Searches keep the fused order for {}: {}", props.retryInterval(), why);
    }

    private String meaningless(RerankProbe probe) {
        return ("Reranker %s at %s does not tell a right passage (%.3f) from a wrong one (%.3f). Start it with its "
                + "chat template and hf_overrides").formatted(props.model(), props.url(), probe.right(), probe.wrong());
    }

    private Reranker evaluationReranker() {
        if (evaluation == null) {
            throw new IllegalStateException("Reranking is switched off (gata.llm.rerank.enabled, RERANK_ENABLED)");
        }
        return evaluation;
    }

    @Override
    @PreDestroy
    public void close() {
        for (Reranker r : new Reranker[]{search, evaluation}) {
            if (r instanceof VllmReranker vllm) {
                vllm.close();
            }
        }
    }
}
