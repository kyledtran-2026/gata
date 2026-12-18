package net.peaxy.gata.intake.context;

import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.LlmService.Completion;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Writes a chunk's context line with the chat model. Reads and stores nothing.
 *
 * <p>Calls pass one fair semaphore of {@code gata.context.max-concurrent-calls} permits, shared by
 * every run. A cut-off answer is retried once with another seed and a temperature of at least
 * {@value #RETRY_MIN_TEMPERATURE}; a second cut-off, invalid JSON, or a line that fails
 * {@link ContextPrompt#clean} is a {@link Failure}, and the chunk keeps its plain header. A Failure
 * carries the calls that failed, in order, for gata_llm_failures; a line that fails cleaning is
 * recorded as NO_USABLE_ANSWER with the model's whole answer.
 */
@Service
@EnableConfigurationProperties(ContextProperties.class)
public class ContextGenerator {

    private static final Logger LOG = LoggerFactory.getLogger(ContextGenerator.class);

    static final double RETRY_MIN_TEMPERATURE = 0.7;

    /**
     * @param header  document line and heading path, without a context line
     * @param opening the start of the chunk's section when the chunk does not open it
     */
    public record Input(String header, @Nullable String opening, String text) {
    }

    public sealed interface Outcome permits Result, Failure {
        long durationMs();
    }

    public record Result(String context, long durationMs, @Nullable Integer outputTokens) implements Outcome {
    }

    /** @param calls the calls that failed, in order, to be stored with the failed line */
    public record Failure(String error, long durationMs, List<FailedCall> calls) implements Outcome {

        public Failure {
            calls = List.copyOf(calls);
        }

        /** A failure without recorded calls, for tests. */
        public Failure(String error, long durationMs) {
            this(error, durationMs, List.of());
        }
    }

    private final LlmService llm;
    private final ContextProperties props;
    private final Semaphore calls;

    public ContextGenerator(LlmService llm, ContextProperties props) {
        this.llm = llm;
        this.props = props;
        this.calls = new Semaphore(props.maxConcurrentCalls(), true);
    }

    public String model() {
        return llm.chatModel();
    }

    /**
     * @throws LlmException.Unavailable when the chat server is down
     * @throws CancellationException    when interrupted while waiting for a permit
     */
    public Outcome generate(Input input) {
        String user = ContextPrompt.user(input.header(), input.opening(), input.text());
        try {
            calls.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting for a chat call");
        }
        long start = System.nanoTime();
        try {
            LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
            List<FailedCall> failed = new ArrayList<>(2);
            Completion<ContextPrompt.Answer> answer;
            try {
                answer = llm.chatJsonCompletion(ContextPrompt.SYSTEM, user, ContextPrompt.schema(),
                        ContextPrompt.Answer.class, options);
            } catch (LlmException.Truncated cutOff) {
                FailedCall.add(failed, cutOff);
                LOG.info("Context line cut off at {} tokens; retrying with another seed", props.maxTokens());
                try {
                    answer = llm.chatJsonCompletion(ContextPrompt.SYSTEM, user, ContextPrompt.schema(),
                            ContextPrompt.Answer.class,
                            options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE));
                } catch (LlmException.Rejected again) {
                    FailedCall.add(failed, again);
                    return new Failure(again.getMessage(), elapsed(start), failed);
                }
            } catch (LlmException.Rejected unusable) {
                FailedCall.add(failed, unusable);
                return new Failure(unusable.getMessage(), elapsed(start), failed);
            }
            String[] problem = new String[1];
            String line = ContextPrompt.clean(answer.value().context(), input.header(), input.opening(), input.text(),
                    problem);
            if (line == null) {
                String error = problem[0] == null ? "The model's context line was not usable" : problem[0];
                if (answer.call() != null) {
                    failed.add(new FailedCall(FailedCall.Kind.NO_USABLE_ANSWER, error, answer.call()));
                }
                return new Failure(error, elapsed(start), failed);
            }
            return new Result(line, elapsed(start), answer.outputTokens());
        } finally {
            calls.release();
        }
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
