package net.peaxy.gata.intake.learning.induction;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Writes a generated profile as YAML a person can read and edit
 * (claude/extraction-learning-plan.md, section 5): an induced draft, or any profile tree with
 * comments, such as the chat model's.
 *
 * <p>The text is the tree and nothing else: reading it back gives the same tree, so what a person
 * accepts is what was scored. Written by hand rather than by a YAML library, because the point is
 * the layout a person reviews: a comment above each rule with what it rests on (an induced rule's
 * evidence, the model's reason), patterns in single quotes so backslashes stay as written, short
 * lists on one line, and the key order of the built-in profiles. A string with a line break is
 * double-quoted with escapes, because a single-quoted one would read back with a space in its place.
 */
public final class ProfileYamlWriter {

    private static final String INDENT = "  ";
    /** Keys written without quotes; anything else ("0") is quoted, so YAML cannot read it as a number. */
    private static final Pattern PLAIN_KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_-]*");
    /** Lists of at most this many scalars go on one line ({@code in: ['TITLE', 'PARAGRAPH']}). */
    private static final int FLOW_LIST = 4;

    private ProfileYamlWriter() {
    }

    /**
     * @param header comment lines for the top of the file (without "#"), such as where the profile
     *               was induced from
     */
    public static String write(ProfileDraft draft, List<String> header) {
        List<List<String>> ruleComments = draft.rules().stream().map(r -> evidence(r.option())).toList();
        RuleInducer.BodyTitles b = draft.bodyTitles();
        List<String> bodyTitleComments = b == null ? List.of() : List.of("Titles that are only a number and text, "
                + "and do not count up: " + b.matches() + " seen, " + percent(b.sequenceShare()) + " counting up; "
                + examples(b.examples()));
        return writeTree(draft.tree(), header, ruleComments, bodyTitleComments);
    }

    /**
     * Any profile tree: name, description, structure and chunking, in that order, with keys within
     * them in the tree's order.
     *
     * @param ruleComments      comment lines above each heading rule, in rule order; a rule without
     *                          an entry gets none
     * @param bodyTitleComments comment lines above {@code bodyTitles}
     */
    @SuppressWarnings("unchecked")
    public static String writeTree(Map<String, Object> tree, List<String> header, List<List<String>> ruleComments,
                                   List<String> bodyTitleComments) {
        StringBuilder out = new StringBuilder();
        header.forEach(line -> out.append(comment(line)).append('\n'));
        if (!header.isEmpty()) {
            out.append('\n');
        }
        scalarEntry(out, 0, "name", tree.get("name"));
        scalarEntry(out, 0, "description", tree.get("description"));
        out.append('\n').append("structure:\n");

        Map<String, Object> structure = (Map<String, Object>) tree.get("structure");
        List<Object> rules = (List<Object>) structure.getOrDefault("headings", List.of());
        if (rules.isEmpty()) {
            out.append(INDENT).append("headings: []\n");
        } else {
            out.append(INDENT).append("headings:\n");
            for (int i = 0; i < rules.size(); i++) {
                out.append('\n');
                for (String line : i < ruleComments.size() ? ruleComments.get(i) : List.<String>of()) {
                    out.append(INDENT.repeat(2)).append(comment(line)).append('\n');
                }
                listItemMap(out, 2, (Map<?, ?>) rules.get(i));
            }
        }
        for (Map.Entry<String, Object> e : structure.entrySet()) {
            if (e.getKey().equals("headings")) {
                continue;
            }
            out.append('\n');
            if (e.getKey().equals("bodyTitles")) {
                bodyTitleComments.forEach(line -> out.append(INDENT).append(comment(line)).append('\n'));
            }
            entry(out, 1, e.getKey(), e.getValue());
        }
        out.append('\n');
        entry(out, 0, "chunking", tree.get("chunking"));
        // A profile tree from a file may hold more sections (tables, questions); write them as they are.
        for (Map.Entry<String, Object> e : tree.entrySet()) {
            if (!List.of("name", "description", "structure", "chunking").contains(e.getKey())) {
                out.append('\n');
                entry(out, 0, e.getKey(), e.getValue());
            }
        }
        return out.toString();
    }

    /** The comment above a rule: what it covers, how well it counts up, and examples. */
    static List<String> evidence(RuleOption o) {
        // A keyword seen once per document has no repeated level: kept on support alone, nothing to count.
        String sequence = o.sequenceShare() == 0 ? "no repeated level to count" : percent(o.sequenceShare()) + " counting up";
        return List.of(
                "%s: %d %s (%s), %s, %s in paragraphs".formatted(o.template().name(), o.matches(),
                        o.matches() == 1 ? "candidate" : "candidates", percent(o.support()), sequence,
                        percent(o.paragraphShare())),
                examples(o.examples()));
    }

    // ---------------------------------------------------------------- emitting

    private static void entry(StringBuilder out, int level, String key, Object value) {
        switch (value) {
            case Map<?, ?> map when map.isEmpty() -> out.append(INDENT.repeat(level)).append(key(key)).append(": {}\n");
            case Map<?, ?> map when level >= 2 && allScalars(map.values()) ->
                    out.append(INDENT.repeat(level)).append(key(key)).append(": ").append(flowMap(map)).append('\n');
            case Map<?, ?> map -> {
                out.append(INDENT.repeat(level)).append(key(key)).append(":\n");
                map.forEach((k, v) -> entry(out, level + 1, String.valueOf(k), v));
            }
            case List<?> list when list.isEmpty() -> out.append(INDENT.repeat(level)).append(key(key)).append(": []\n");
            case List<?> list when list.size() <= FLOW_LIST && allScalars(list) && list.stream().allMatch(v -> !(v instanceof String s) || s.length() < 30) ->
                    out.append(INDENT.repeat(level)).append(key(key)).append(": ").append(flowList(list)).append('\n');
            case List<?> list -> {
                out.append(INDENT.repeat(level)).append(key(key)).append(":\n");
                for (Object item : list) {
                    if (item instanceof Map<?, ?> m) {
                        listItemMap(out, level + 1, m);
                    } else {
                        out.append(INDENT.repeat(level + 1)).append("- ").append(scalar(item)).append('\n');
                    }
                }
            }
            default -> scalarEntry(out, level, key, value);
        }
    }

    /** A map as a list item: its first key after "- ", the rest aligned under it. */
    private static void listItemMap(StringBuilder out, int level, Map<?, ?> map) {
        boolean first = true;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            StringBuilder line = new StringBuilder();
            entry(line, level + 1, String.valueOf(e.getKey()), e.getValue());
            String text = line.toString();
            if (first) {
                // "    key: value" becomes "  - key: value" at the item's indent.
                text = INDENT.repeat(level) + "- " + text.substring(INDENT.repeat(level + 1).length());
                first = false;
            }
            out.append(text);
        }
    }

    private static void scalarEntry(StringBuilder out, int level, String key, Object value) {
        out.append(INDENT.repeat(level)).append(key(key)).append(": ").append(scalar(value)).append('\n');
    }

    private static String flowList(List<?> list) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            b.append(i == 0 ? "" : ", ").append(scalar(list.get(i)));
        }
        return b.append(']').toString();
    }

    private static String flowMap(Map<?, ?> map) {
        StringBuilder b = new StringBuilder("{ ");
        boolean first = true;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            b.append(first ? "" : ", ").append(key(String.valueOf(e.getKey()))).append(": ").append(scalar(e.getValue()));
            first = false;
        }
        return b.append(" }").toString();
    }

    /**
     * Strings single-quoted (a quote doubled), so backslashes and colons need no escaping; a string
     * with a line break or another control character double-quoted with escapes; numbers and
     * booleans plain.
     */
    static String scalar(Object value) {
        return switch (value) {
            case null -> "null";
            case Boolean b -> b.toString();
            case Integer i -> i.toString();
            case Long l -> l.toString();
            case Double d -> d.toString();
            case String s when s.chars().anyMatch(c -> c < 0x20) -> doubleQuoted(s);
            case String s -> "'" + s.replace("'", "''") + "'";
            default -> throw new IllegalArgumentException("Cannot write " + value.getClass().getSimpleName()
                    + " as a YAML scalar");
        };
    }

    private static String doubleQuoted(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\' -> b.append("\\\\");
                case '"' -> b.append("\\\"");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    private static String key(String key) {
        return PLAIN_KEY.matcher(key).matches() ? key : scalar(key);
    }

    private static boolean allScalars(Collection<?> values) {
        return values.stream().noneMatch(v -> v instanceof Map<?, ?> || v instanceof List<?>);
    }

    /** One comment line: line breaks become spaces, so text from a document cannot end the comment. */
    private static String comment(String text) {
        return "# " + text.replaceAll("[\\r\\n]+", " ").strip();
    }

    private static String examples(List<String> examples) {
        return examples.isEmpty() ? "no examples"
                : "e.g. " + String.join(" | ", examples.stream().map(e -> "\"" + e + "\"").toList());
    }

    private static String percent(double share) {
        return String.format(Locale.ROOT, "%.0f%%", share * 100);
    }
}
