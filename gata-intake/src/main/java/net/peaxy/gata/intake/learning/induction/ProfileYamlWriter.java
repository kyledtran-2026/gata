package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.learning.induction.ProfileDraft.DraftRule;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Writes an induced profile as YAML a person can read and edit
 * (claude/extraction-learning-plan.md, section 5, step 7).
 *
 * <p>The text is the draft's {@link ProfileDraft#tree()} and nothing else: reading it back gives the
 * same tree, so what a person accepts is what was scored. Written by hand rather than by a YAML
 * library, because the point is the layout a person reviews: a comment above each rule with its
 * evidence (how many candidates it covers, how many count up, examples), patterns in single quotes
 * so backslashes stay as written, short lists on one line, and the key order of the built-in
 * profiles.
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
        StringBuilder out = new StringBuilder();
        header.forEach(line -> out.append(comment(line)).append('\n'));
        if (!header.isEmpty()) {
            out.append('\n');
        }
        Map<String, Object> tree = draft.tree();
        scalarEntry(out, 0, "name", tree.get("name"));
        scalarEntry(out, 0, "description", tree.get("description"));
        out.append('\n').append("structure:\n");

        @SuppressWarnings("unchecked")
        Map<String, Object> structure = (Map<String, Object>) tree.get("structure");
        if (draft.rules().isEmpty()) {
            out.append(INDENT).append("headings: []\n");
        } else {
            out.append(INDENT).append("headings:\n");
            for (DraftRule rule : draft.rules()) {
                out.append('\n');
                for (String line : evidence(rule.option())) {
                    out.append(INDENT.repeat(2)).append(comment(line)).append('\n');
                }
                listItemMap(out, 2, rule.tree());
            }
        }
        for (Map.Entry<String, Object> e : structure.entrySet()) {
            if (e.getKey().equals("headings")) {
                continue;
            }
            out.append('\n');
            if (e.getKey().equals("bodyTitles") && draft.bodyTitles() != null) {
                RuleInducer.BodyTitles b = draft.bodyTitles();
                out.append(INDENT).append(comment("Titles that are only a number and text, and do not count up: "
                        + b.matches() + " seen, " + percent(b.sequenceShare()) + " counting up; "
                        + examples(b.examples()))).append('\n');
            }
            entry(out, 1, e.getKey(), e.getValue());
        }
        out.append('\n');
        entry(out, 0, "chunking", tree.get("chunking"));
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

    /** Strings single-quoted (a quote doubled), so backslashes and colons need no escaping; numbers and booleans plain. */
    static String scalar(Object value) {
        return switch (value) {
            case null -> "null";
            case Boolean b -> b.toString();
            case Integer i -> i.toString();
            case Long l -> l.toString();
            case Double d -> d.toString();
            case String s -> "'" + s.replace("'", "''") + "'";
            default -> throw new IllegalArgumentException("Cannot write " + value.getClass().getSimpleName()
                    + " as a YAML scalar");
        };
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
