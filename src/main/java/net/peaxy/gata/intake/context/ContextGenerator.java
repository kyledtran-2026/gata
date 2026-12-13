package net.peaxy.gata.intake.context;

import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.intake.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.LlmService.Completion;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Writes a chunk's context line with the chat model. Reads and stores nothing.
 *
 * <p>Calls pass one fair semaphore of {@code gata.context.max-concurrent-calls} permits, shared by
 * every run. A cut-off answer is retried once with another seed and a temperature of at least
 * {@value #RETRY_MIN_TEMPERATURE}; a second cut-off, invalid JSON, or a line that fails
 * {@link ContextPrompt#clean} is a {@link Failure}, and the chunk keeps its plain header.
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

    public record Failure(String error, long durationMs) implements Outcome {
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
            Completion<ContextPrompt.Answer> answer;
            try {
                try {
                    answer = llm.chatJsonCompletion(ContextPrompt.SYSTEM, user, ContextPrompt.schema(),
                            ContextPrompt.Answer.class, options);
                } catch (LlmException.Truncated cutOff) {
                    LOG.info("Context line cut off at {} tokens; retrying with another seed", props.maxTokens());
                    answer = llm.chatJsonCompletion(ContextPrompt.SYSTEM, user, ContextPrompt.schema(),
                            ContextPrompt.Answer.class,
                            options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE));
                }
            } catch (LlmException.Rejected unusable) {
                return new Failure(unusable.getMessage(), elapsed(start));
            }
            String[] problem = new String[1];
            String line = ContextPrompt.clean(answer.value().context(), input.header(), input.opening(), input.text(),
                    problem);
            return line == null ? new Failure(problem[0], elapsed(start))
                    : new Result(line, elapsed(start), answer.outputTokens());
        } finally {
            calls.release();
        }
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
