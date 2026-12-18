package net.peaxy.gata.intake.questions;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.LlmService.Completion;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.questions.profile.QuestionProfile;
import net.peaxy.gata.intake.questions.settings.QuestionSettings;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * Writes the questions one chunk answers, for one audience, with the chat model.
 *
 * <p>Works on the chunk's text and the profile only; it reads neither the database nor the
 * object store, so the preview and step 600 send exactly the same request for the same chunk.
 *
 * <p><b>Concurrency.</b> Calls pass through one fair semaphore of
 * {@code gata.questions.max-concurrent-calls} permits, shared by every run and preview because this
 * is a singleton, so the chat server never sees more question requests than it serves in parallel.
 *
 * <p><b>Repetition loops.</b> As with table descriptions: the schema bounds the list and each
 * question, {@code gata.questions.max-tokens} bounds the call, and a cut-off call is retried once
 * with a new seed and a temperature of at least {@value #RETRY_MIN_TEMPERATURE}. A second cut-off,
 * or an answer with no usable question, is a {@link Failure}: the chunk is still found by its content.
 *
 * <p><b>Failed calls.</b> A {@link Failure} carries every call that failed for the chunk, in
 * order: a cut-off and its failed retry are two. A cut-off whose retry succeeds gives a Result, and
 * the cut-off is not kept: only items that are still failed have records.
 */
@Service
public class QuestionGenerator {

    private static final Logger LOG = LoggerFactory.getLogger(QuestionGenerator.class);

    /** Temperature floor of the retry after a cut-off: greedy decoding would take the same path again. */
    static final double RETRY_MIN_TEMPERATURE = 0.7;

    /**
     * A list marker the model put in front of a question despite the schema: "1. ", "2) ", "- ",
     * "Q3: ". Whitespace after the marker is required, so "1.5 kW" and "-40 °C" keep their numbers.
     */
    private static final Pattern MARKER = Pattern.compile("^(?:[-*•]\\s+|\\(?\\d{1,2}[.)]\\s+|Q\\d{0,2}[:.]\\s+)");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern END_PUNCTUATION = Pattern.compile("[\\s?.!]+$");

    /** The chunk as it is embedded: header, kind, text. */
    public record Input(String header, ChunkKind kind, String text) {
    }

    /** What generating for one chunk gave. */
    public sealed interface Outcome permits Result, Failure {
        String model();

        String promptVersion();

        long durationMs();
    }

    /**
     * Questions for one chunk.
     *
     * @param questions      cleaned, most likely first, at most the requested count
     * @param dropped        answers removed by cleaning: duplicates, fragments, or beyond the count
     * @param durationMs     time in the model calls, a retry after a cut-off included; not time queued
     * @param promptTokens   tokens of the request, when the server reported usage
     * @param outputTokens   tokens generated, reasoning included, when the server reported usage
     * @param reasoningChars length of the reasoning the server returned apart from the answer
     */
    public record Result(List<String> questions, int dropped, String model, String promptVersion, long durationMs,
                         @Nullable Integer promptTokens, @Nullable Integer outputTokens, int reasoningChars)
            implements Outcome {
    }

    /**
     * A model answer that could not be used (cut off twice, invalid JSON, no usable question).
     *
     * @param outputTokens tokens the model generated in its last call, when the server reported them
     * @param calls        the calls that failed, in order, to be stored with the failed set
     */
    public record Failure(String error, String model, String promptVersion, long durationMs,
                          @Nullable Integer outputTokens, List<FailedCall> calls) implements Outcome {

        public Failure {
            calls = List.copyOf(calls);
        }

        /** A failure without recorded calls, for tests and for failures that never reached a model. */
        public Failure(String error, String model, String promptVersion, long durationMs,
                       @Nullable Integer outputTokens) {
            this(error, model, promptVersion, durationMs, outputTokens, List.of());
        }
    }

    /** Questions after cleaning, and how many answers were removed. */
    record Cleaned(List<String> questions, int dropped) {
    }

    private final LlmService llm;
    private final QuestionProperties props;
    /** Fair, so chunks are served in the order they started waiting, across runs and previews. */
    private final Semaphore calls;

    public QuestionGenerator(LlmService llm, QuestionProperties props) {
        this.llm = llm;
        this.props = props;
        this.calls = new Semaphore(props.maxConcurrentCalls(), true);
    }

    /**
     * @param perChunk questions asked for, 1 to {@link QuestionSettings#MAX_PER_CHUNK}
     * @return the questions; a {@link Failure} when the model's answer is unusable
     * @throws LlmException.Unavailable when the chat server is unavailable
     * @throws CancellationException    when the thread is interrupted while waiting for a permit
     */
    public Outcome generate(Input input, QuestionProfile profile, int perChunk) {
        if (perChunk < 1 || perChunk > QuestionSettings.MAX_PER_CHUNK) {
            throw new IllegalArgumentException("perChunk must be between 1 and " + QuestionSettings.MAX_PER_CHUNK);
        }
        if (input.text() == null || input.text().isBlank()) {
            throw new IllegalArgumentException("The chunk has no text to ask about");
        }
        String system = QuestionPrompt.system(profile);
        String user = QuestionPrompt.user(input.header(), input.kind(), input.text(), perChunk);
        String version = QuestionPrompt.version(profile);
        var schema = QuestionPrompt.schema(perChunk);
        try {
            calls.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting for a chat call");
        }
        try {
            long start = System.nanoTime();
            LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
            List<FailedCall> failed = new ArrayList<>(2);
            Completion<GeneratedQuestions> answer;
            try {
                answer = llm.chatJsonCompletion(system, user, schema, GeneratedQuestions.class, options);
            } catch (LlmException.Truncated cutOff) {
                FailedCall.add(failed, cutOff);
                LOG.info("Questions cut off at {} tokens; retrying with another seed", props.maxTokens());
                try {
                    answer = llm.chatJsonCompletion(system, user, schema, GeneratedQuestions.class,
                            options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE));
                } catch (LlmException.Rejected again) {
                    FailedCall.add(failed, again);
                    String error = again instanceof LlmException.Truncated
                            ? again.getMessage() + " (also after a retry with another seed)" : again.getMessage();
                    return new Failure(error, llm.chatModel(), version, elapsed(start), tokens(again), failed);
                }
            } catch (LlmException.Rejected unusable) {
                FailedCall.add(failed, unusable);
                return new Failure(unusable.getMessage(), llm.chatModel(), version, elapsed(start), tokens(unusable),
                        failed);
            }
            long durationMs = elapsed(start);
            Cleaned cleaned = clean(answer.value().questions(), perChunk);
            if (cleaned.questions().isEmpty()) {
                String error = "The model returned no usable question (" + answer.value().questions().size()
                        + " answers, all duplicates or fragments)";
                if (answer.call() != null) {
                    // The answer is kept whole in the record, so the dropped questions can be seen.
                    failed.add(new FailedCall(FailedCall.Kind.NO_USABLE_ANSWER, error, answer.call()));
                }
                return new Failure(error, llm.chatModel(), version, durationMs, answer.outputTokens(), failed);
            }
            return new Result(cleaned.questions(), cleaned.dropped(), llm.chatModel(), version, durationMs,
                    answer.promptTokens(), answer.outputTokens(), answer.reasoningChars());
        } finally {
            calls.release();
        }
    }

    /** The chat model questions are written with now, to compare with the model stored on a set. */
    public String model() {
        return llm.chatModel();
    }

    /**
     * Tidies the model's list, keeping its order: whitespace collapsed, a leading list marker
     * removed, fragments shorter than {@link QuestionPrompt#MIN_QUESTION_CHARS} dropped, repeats
     * dropped (ignoring case and end punctuation, so "How is X reset?" and "how is x reset" are one),
     * and the list cut at {@code limit}.
     */
    static Cleaned clean(List<String> raw, int limit) {
        List<String> kept = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String q : raw) {
            if (kept.size() == limit) {
                break;
            }
            if (q == null) {
                continue;
            }
            String text = MARKER.matcher(SPACES.matcher(q).replaceAll(" ").strip()).replaceFirst("").strip();
            if (text.length() < QuestionPrompt.MIN_QUESTION_CHARS) {
                continue;
            }
            String key = END_PUNCTUATION.matcher(text.toLowerCase(Locale.ROOT)).replaceFirst("");
            if (seen.add(key)) {
                kept.add(text);
            }
        }
        return new Cleaned(List.copyOf(kept), raw.size() - kept.size());
    }

    private static @Nullable Integer tokens(LlmException.Rejected e) {
        return e instanceof LlmException.Truncated t ? t.outputTokens() : null;
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
