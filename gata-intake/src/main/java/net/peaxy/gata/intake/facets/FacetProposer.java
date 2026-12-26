package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.LlmService.Completion;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Asks the chat model what one document covers and checks the answer against the document. One call,
 * and a second with another seed when the first was cut off. Reads and stores nothing.
 */
@Service
public class FacetProposer {

    private static final Logger LOG = LoggerFactory.getLogger(FacetProposer.class);

    /** Temperature floor of the retry after a cut-off, so it does not follow the same path. */
    static final double RETRY_MIN_TEMPERATURE = 0.7;

    public sealed interface Outcome permits Result, Failure {
        long durationMs();
    }

    /** The checked answer; no facets at all is a result, not a failure. */
    public record Result(FacetEvidence.Checked checked, long durationMs, @Nullable Integer promptTokens,
                         @Nullable Integer outputTokens) implements Outcome {
    }

    /** No usable answer, with the calls that failed, to be stored for the failure API. */
    public record Failure(String error, long durationMs, List<FailedCall> calls) implements Outcome {

        public Failure {
            calls = List.copyOf(calls);
        }
    }

    private final LlmService llm;
    private final FacetProperties props;

    public FacetProposer(LlmService llm, FacetProperties props) {
        this.llm = llm;
        this.props = props;
    }

    public String model() {
        return llm.chatModel();
    }

    /**
     * A timeout is this document's {@link Failure}: the step makes one call per document, so there is
     * no streak that could point at the server.
     *
     * @throws LlmException.Unavailable when the chat server does not answer at all
     */
    public Outcome propose(FacetInput input) {
        String user = FacetPrompt.user(input);
        return llm.withPermit(LlmService.Role.CHAT, () -> {
            long start = System.nanoTime();
            List<FailedCall> failed = new ArrayList<>(2);
            LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
            Completion<ProposedFacets> answer;
            try {
                try {
                    answer = ask(user, options);
                } catch (LlmException.Truncated cutOff) {
                    FailedCall.add(failed, cutOff);
                    LOG.info("Document facets cut off at {} tokens; retrying with another seed", props.maxTokens());
                    answer = ask(user, options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE),
                            RETRY_MIN_TEMPERATURE));
                }
            } catch (LlmException.Rejected unusable) {
                FailedCall.add(failed, unusable);
                return new Failure(unusable.getMessage(), elapsed(start), failed);
            } catch (LlmException.TimedOut timeout) {
                FailedCall.add(failed, FailedCall.Kind.TIMED_OUT, timeout);
                return new Failure("Timed out: " + timeout.getMessage(), elapsed(start), failed);
            }
            return new Result(FacetEvidence.check(answer.value().facets(), input), elapsed(start),
                    answer.promptTokens(), answer.outputTokens());
        });
    }

    private Completion<ProposedFacets> ask(String user, LlmCallOptions options) {
        return llm.chatJsonCompletion(FacetPrompt.SYSTEM, user, FacetPrompt.SCHEMA, ProposedFacets.class, options);
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
