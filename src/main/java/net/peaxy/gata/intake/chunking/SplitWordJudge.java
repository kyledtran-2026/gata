package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.intake.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.LlmService.Completion;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * Asks the chat model whether hyphenated forms are words broken at a line end, one batch per call.
 * Reads nothing and stores nothing: the service supplies the evidence and stores the answers.
 */
@Service
@EnableConfigurationProperties(SplitWordProperties.class)
public class SplitWordJudge {

    private static final Logger LOG = LoggerFactory.getLogger(SplitWordJudge.class);

    /** Temperature floor of the retry after a cut-off, so it does not follow the same path. */
    static final double RETRY_MIN_TEMPERATURE = 0.7;

    /**
     * One form to judge.
     *
     * @param id          position in the batch, from 1; the model answers by it
     * @param occurrences times the hyphenated form is printed in the project
     * @param joinedCount times the joined spelling appears in the project
     * @param contexts    sentences that contain the form
     */
    public record Item(int id, String form, String joined, long occurrences, long joinedCount, List<String> contexts) {
    }

    /**
     * What one batch gave.
     *
     * @param broken  per item id that was answered: whether the hyphen marks a line break
     * @param error   why the answer could not be used; the batch's forms stay undecided
     */
    public record Verdicts(Map<Integer, Boolean> broken, @Nullable String error) {
    }

    private final LlmService llm;
    private final SplitWordProperties props;

    public SplitWordJudge(LlmService llm, SplitWordProperties props) {
        this.llm = llm;
        this.props = props;
    }

    /** @throws LlmException.Unavailable when the chat server cannot be reached */
    public Verdicts judge(List<Item> items) {
        if (items.isEmpty()) {
            return new Verdicts(Map.of(), null);
        }
        String user = SplitWordPrompt.user(items);
        var schema = SplitWordPrompt.schema(items.size());
        LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
        Completion<SplitWordPrompt.Answers> answer;
        try {
            try {
                answer = llm.chatJsonCompletion(SplitWordPrompt.SYSTEM, user, schema, SplitWordPrompt.Answers.class, options);
            } catch (LlmException.Truncated cutOff) {
                LOG.info("Split-word answer cut off at {} tokens; retrying with another seed", props.maxTokens());
                answer = llm.chatJsonCompletion(SplitWordPrompt.SYSTEM, user, schema, SplitWordPrompt.Answers.class,
                        options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE));
            }
        } catch (LlmException.Rejected unusable) {
            return new Verdicts(Map.of(), unusable.getMessage());
        }
        return new Verdicts(accepted(answer.value(), items), null);
    }

    public String model() {
        return llm.chatModel();
    }

    /**
     * The answers that name an item of the batch, first answer per item. An answer for an unknown
     * id, or a second one for an item, is ignored; an item without an answer stays undecided.
     */
    static Map<Integer, Boolean> accepted(SplitWordPrompt.@Nullable Answers answers, List<Item> items) {
        Set<Integer> ids = items.stream().map(Item::id).collect(Collectors.toSet());
        Map<Integer, Boolean> out = new LinkedHashMap<>();
        if (answers == null || answers.answers() == null) {
            return out;
        }
        for (SplitWordPrompt.Answer a : answers.answers()) {
            if (a != null && a.id() != null && a.broken() != null && ids.contains(a.id())) {
                out.putIfAbsent(a.id(), a.broken());
            }
        }
        return out;
    }
}
