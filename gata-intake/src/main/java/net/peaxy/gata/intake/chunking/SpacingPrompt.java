package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.PromptVersion;

import java.util.List;
import java.util.Map;

/**
 * What the chat model is asked about letter-spaced clauses the dictionary repair could not read.
 *
 * <p>The model writes each clause back with the spaces inside words removed. The code keeps an
 * answer only when its characters, whitespace aside, are the clause's own, so a wrong answer can at
 * worst join or split at the wrong place, never change a letter, a value or a name.
 */
public final class SpacingPrompt {

    static final String SYSTEM = """
            You repair text from technical manuals that were converted from PDF. The conversion put \
            spaces inside words: "accel e rated corrosion ca n occu r on u nd erbody pa rts" stands \
            for "accelerated corrosion can occur on underbody parts".

            For each numbered clause, write it again with the spaces that split a word removed and \
            the spaces between words kept. Rules:
            - Only remove spaces. Never add, remove, change or reorder any other character: keep \
            every letter, digit, punctuation mark and capital as printed, even a misspelling.
            - Keep part numbers, values and units as printed ("40 ° F", "3432A-0032 R").
            - Names and trade terms count as words ("Peterbilt", "Meritor", "interaxle").
            - The text before and after a clause is only there to help; do not repeat it.
            - When you cannot tell where the words end, answer an empty reading.""";

    /** Answers: one per clause, id first, so the model names the clause before it writes it. */
    static JsonSchema schema(int items) {
        Map<String, Object> answer = Map.of(
                "type", "object",
                "properties", JsonSchema.ordered(
                        "id", Map.of("type", "integer"),
                        "reading", Map.of("type", "string")),
                "required", List.of("id", "reading"),
                "additionalProperties", false);
        return new JsonSchema("spaced_clauses", Map.of(
                "type", "object",
                "properties", Map.of("answers", Map.of(
                        "type", "array", "items", answer, "minItems", items, "maxItems", items)),
                "required", List.of("answers"),
                "additionalProperties", false));
    }

    /** The model's answer. */
    public record Answers(List<Answer> answers) {
    }

    public record Answer(Integer id, String reading) {
    }

    /** Changes exactly when the system prompt, the item format, or the answer schema changes. */
    static final String VERSION = PromptVersion.of(SYSTEM,
            user(List.of(new SpacingJudge.Item(1, "a b", "x", "y"))), schema(1).schema());

    private SpacingPrompt() {
    }

    static String user(List<SpacingJudge.Item> items) {
        StringBuilder out = new StringBuilder("Clauses:\n");
        for (SpacingJudge.Item item : items) {
            out.append('\n').append(item.id()).append(". \"").append(item.clause()).append("\"\n");
            if (!item.before().isBlank()) {
                out.append("   before: \"").append(item.before()).append("\"\n");
            }
            if (!item.after().isBlank()) {
                out.append("   after: \"").append(item.after()).append("\"\n");
            }
        }
        return out.toString();
    }
}
