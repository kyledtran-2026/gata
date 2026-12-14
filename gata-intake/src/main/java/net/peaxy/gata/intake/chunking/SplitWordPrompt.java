package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.PromptVersion;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the chat model is asked about hyphenated word forms the vocabulary could not decide.
 *
 * <p>The model answers one yes/no per form and writes no text: the code removes the hyphen, so a
 * wrong answer can at worst join or keep one word, never change a value.
 */
public final class SplitWordPrompt {

    static final String SYSTEM = """
            You check words in technical manuals that were converted from PDF. A word broken across \
            two lines was printed with a hyphen at the end of the first line, and the conversion \
            kept that hyphen, so "HYDRAU-LIC" can stand for "HYDRAULIC".

            Other hyphens belong to the spelling and must stay:
            - compounds: tie-down, lock-nut, fail-safe;
            - units and abbreviations: in-lb, ft-lb, lb-in, kg-m;
            - prefixes that keep a hyphen or change the meaning without it: re-cover (cover again) \
            is not recover, re-sign is not resign, pre-test, non-slip, self-test, co-op;
            - a shared ending: "pre- and post-test".

            For each numbered item, decide whether its hyphen only marks a word broken at a line end \
            (broken: true; the hyphen will be removed) or belongs to the word's spelling (broken: \
            false; the text stays as printed). Use the sentences given and the counts of how often \
            each spelling appears in the project's documents. When unsure, answer false: a broken \
            word left in place does less harm than two words joined into one.""";

    /** Answers: one per item, id first, so the model names the item before it decides. */
    static JsonSchema schema(int items) {
        Map<String, Object> answer = Map.of(
                "type", "object",
                "properties", JsonSchema.ordered(
                        "id", Map.of("type", "integer"),
                        "broken", Map.of("type", "boolean")),
                "required", List.of("id", "broken"),
                "additionalProperties", false);
        return new JsonSchema("split_words", Map.of(
                "type", "object",
                "properties", Map.of("answers", Map.of(
                        "type", "array", "items", answer, "minItems", items, "maxItems", items)),
                "required", List.of("answers"),
                "additionalProperties", false));
    }

    /** The model's answer. */
    public record Answers(List<Answer> answers) {
    }

    public record Answer(Integer id, Boolean broken) {
    }

    /** Changes exactly when the system prompt, the item format, or the answer schema changes. */
    static final String VERSION = PromptVersion.of(SYSTEM, user(List.of(new SplitWordJudge.Item(1, "a-b", "ab", 1, 0,
            List.of("x")))), schema(1).schema());

    private static final int MAX_CONTEXTS = 3;

    private SplitWordPrompt() {
    }

    static String user(List<SplitWordJudge.Item> items) {
        StringBuilder out = new StringBuilder("Items:\n");
        for (SplitWordJudge.Item item : items) {
            out.append('\n').append(item.id()).append(". ").append(item.form())
                    .append("  (joined: ").append(item.joined()).append(")\n")
                    .append("   printed with the hyphen ").append(item.occurrences()).append(times(item.occurrences()))
                    .append("; joined spelling ").append(item.joinedCount()).append(times(item.joinedCount())).append('\n');
            item.contexts().stream().limit(MAX_CONTEXTS)
                    .forEach(c -> out.append("   - \"").append(c).append("\"\n"));
        }
        return out.toString();
    }

    private static String times(long n) {
        return n == 1 ? " time" : " times";
    }

    /**
     * The words around the first occurrence of a form in a text, whitespace collapsed, with "..."
     * where the text was cut; null when the form does not occur. The hyphen is shown as printed.
     */
    static String snippet(String text, String formKey, int width) {
        Matcher m = occurrence(formKey).matcher(text);
        if (!m.find()) {
            return null;
        }
        int half = Math.max(0, (width - (m.end() - m.start())) / 2);
        int from = Math.max(0, m.start() - half);
        int to = Math.min(text.length(), m.end() + half);
        // Cut at spaces, so no word is shown in part.
        if (from > 0) {
            int space = text.indexOf(' ', from);
            from = space >= 0 && space < m.start() ? space + 1 : from;
        }
        if (to < text.length()) {
            int space = text.lastIndexOf(' ', to);
            to = space > m.end() ? space : to;
        }
        String body = text.substring(from, to).replaceAll("\\s+", " ").strip();
        return (from > 0 ? "..." : "") + body + (to < text.length() ? "..." : "");
    }

    /** The form as {@code TextRepair} finds it: any case, an optional space after the hyphen. */
    static Pattern occurrence(String formKey) {
        int dash = formKey.indexOf('-');
        return Pattern.compile("(?<![\\p{L}\\p{N}_-])" + Pattern.quote(formKey.substring(0, dash)) + "- ?"
                + Pattern.quote(formKey.substring(dash + 1)) + "(?![\\p{L}\\p{N}_-])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
