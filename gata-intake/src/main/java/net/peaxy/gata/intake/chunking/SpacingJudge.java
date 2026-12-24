package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.extraction.structure.LetterSpacing;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.LlmService.Completion;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Asks the chat model to read letter-spaced clauses, one batch per call. Reads nothing and stores
 * nothing: the service supplies the clauses and stores the readings.
 */
@Service
@EnableConfigurationProperties(SpacingDecisionProperties.class)
public class SpacingJudge {

    private static final Logger LOG = LoggerFactory.getLogger(SpacingJudge.class);

    /** Temperature floor of the retry after a cut-off, so it does not follow the same path. */
    static final double RETRY_MIN_TEMPERATURE = 0.7;

    /**
     * One clause to read.
     *
     * @param id     position in the batch, from 1; the model answers by it
     * @param clause the clause as printed
     * @param before the text before it in the same element, as stored; may be empty
     * @param after  the text after it; may be empty
     */
    public record Item(int id, String clause, String before, String after) {
    }

    /**
     * What one batch gave.
     *
     * @param readings per item id: a reading that changes only spaces
     * @param refused  item ids whose reading changed other characters
     * @param unsure   item ids answered with an empty reading, the clause itself, or not at all
     * @param error    why the answer could not be used; the batch's clauses stay open
     */
    public record Readings(Map<Integer, String> readings, List<Integer> refused, List<Integer> unsure,
                           @Nullable String error) {
    }

    private final LlmService llm;
    private final SpacingDecisionProperties props;

    public SpacingJudge(LlmService llm, SpacingDecisionProperties props) {
        this.llm = llm;
        this.props = props;
    }

    /** @throws LlmException.Unavailable when the chat server cannot be reached */
    public Readings judge(List<Item> items) {
        if (items.isEmpty()) {
            return new Readings(Map.of(), List.of(), List.of(), null);
        }
        String user = SpacingPrompt.user(items);
        var schema = SpacingPrompt.schema(items.size());
        LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
        Completion<SpacingPrompt.Answers> answer;
        try {
            try {
                answer = llm.chatJsonCompletion(SpacingPrompt.SYSTEM, user, schema, SpacingPrompt.Answers.class, options);
            } catch (LlmException.Truncated cutOff) {
                LOG.info("Spacing answer cut off at {} tokens; retrying with another seed", props.maxTokens());
                answer = llm.chatJsonCompletion(SpacingPrompt.SYSTEM, user, schema, SpacingPrompt.Answers.class,
                        options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE));
            }
        } catch (LlmException.Rejected unusable) {
            return new Readings(Map.of(), List.of(), items.stream().map(Item::id).toList(), unusable.getMessage());
        }
        return accepted(answer.value(), items);
    }

    public String model() {
        return llm.chatModel();
    }

    /**
     * The answers kept: the first answer per item of the batch whose reading has the clause's
     * characters (whitespace aside) and differs from it. An answer for an unknown id, or a second
     * one for an item, is ignored.
     */
    static Readings accepted(SpacingPrompt.@Nullable Answers answers, List<Item> items) {
        Map<Integer, Item> byId = new LinkedHashMap<>();
        items.forEach(i -> byId.put(i.id(), i));
        Map<Integer, String> readings = new LinkedHashMap<>();
        Set<Integer> answered = new HashSet<>();
        List<Integer> refused = new ArrayList<>();
        if (answers != null && answers.answers() != null) {
            for (SpacingPrompt.Answer a : answers.answers()) {
                if (a == null || a.id() == null || !byId.containsKey(a.id()) || !answered.add(a.id())) {
                    continue;
                }
                String clause = byId.get(a.id()).clause();
                String reading = a.reading() == null ? "" : LetterSpacing.clauseKey(a.reading());
                if (reading.isEmpty() || reading.equals(LetterSpacing.clauseKey(clause))) {
                    continue;
                }
                if (LetterSpacing.sameLetters(clause, reading)) {
                    readings.put(a.id(), reading);
                } else {
                    refused.add(a.id());
                }
            }
        }
        List<Integer> unsure = byId.keySet().stream()
                .filter(id -> !readings.containsKey(id) && !refused.contains(id)).toList();
        return new Readings(readings, List.copyOf(refused), unsure, null);
    }
}
