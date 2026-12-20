package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.learning.llm.ProfileAnswer.BodyTitle;
import net.peaxy.gata.intake.learning.llm.ProfileAnswer.NumberMapping;
import net.peaxy.gata.intake.learning.llm.ProfileAnswer.Rule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the profile tree from the model's answer, in the shape {@code ProfileParser} reads: the
 * tree is what is checked, scored and written, so the profile a person reviews is the one that was
 * scored. The paths of the tree are the paths {@code ProfileParser} reports
 * ({@code structure.headings[2].pattern}), so a problem sent back for repair names the rule it is
 * about by its place in the answer.
 *
 * <p>Fields that carry nothing are left out rather than written empty: a null depth, an empty
 * heading template, {@code runIn: false}, an empty number map, no body titles, prefix sequence
 * off, no page labels. The written YAML then shows only what the profile does, as the built-in
 * profiles do. Text is stripped of surrounding white space; patterns are kept exactly as written.
 *
 * @param tree              the profile tree
 * @param ruleReasons       the reason of each heading rule, in rule order, for the comment above it
 * @param bodyTitleReasons  the reason of each body-title pattern, in order
 */
public record ProfileAnswerTree(Map<String, Object> tree, List<String> ruleReasons, List<String> bodyTitleReasons) {

    public ProfileAnswerTree {
        ruleReasons = List.copyOf(ruleReasons);
        bodyTitleReasons = List.copyOf(bodyTitleReasons);
    }

    /**
     * @param name     the profile's name
     * @param chunking the baseline's chunking section, kept as it is
     */
    public static ProfileAnswerTree of(ProfileAnswer answer, String name, Map<String, Object> chunking) {
        List<Object> headings = new ArrayList<>();
        List<String> ruleReasons = new ArrayList<>();
        for (Rule rule : answer.headings()) {
            headings.add(rule(rule));
            ruleReasons.add(strip(rule.why()));
        }

        Map<String, Object> structure = new LinkedHashMap<>();
        structure.put("headings", Collections.unmodifiableList(headings));
        List<String> bodyTitleReasons = new ArrayList<>();
        if (!answer.bodyTitles().isEmpty()) {
            List<Object> patterns = new ArrayList<>();
            for (BodyTitle b : answer.bodyTitles()) {
                patterns.add(b.pattern());
                bodyTitleReasons.add(strip(b.why()));
            }
            structure.put("bodyTitles", Collections.unmodifiableList(patterns));
        }
        structure.put("unnumberedTitles", strip(answer.unnumberedTitles()));
        if (answer.prefixSequence()) {
            structure.put("numbering", Map.of("prefixSequence", true));
        }
        if (answer.pageLabels() != null) {
            Map<String, Object> labels = new LinkedHashMap<>();
            labels.put("chapterKey", answer.pageLabels().chapterKey());
            putText(labels, "chapterHeading", answer.pageLabels().chapterHeading());
            putText(labels, "appendixHeading", answer.pageLabels().appendixHeading());
            structure.put("pageLabels", Collections.unmodifiableMap(labels));
        }

        Map<String, Object> tree = new LinkedHashMap<>();
        tree.put("name", name);
        tree.put("description", strip(answer.description()));
        tree.put("structure", Collections.unmodifiableMap(structure));
        tree.put("chunking", chunking);
        return new ProfileAnswerTree(Collections.unmodifiableMap(tree), ruleReasons, bodyTitleReasons);
    }

    private static Map<String, Object> rule(Rule rule) {
        Map<String, Object> m = new LinkedHashMap<>();
        putText(m, "name", rule.name());
        m.put("kind", strip(rule.kind()));
        m.put("in", rule.in().stream().map(ProfileAnswerTree::strip).toList());
        m.put("pattern", rule.pattern());
        if (rule.depth() != null) {
            m.put("depth", rule.depth());
        }
        if (rule.depthOffset() != null) {
            m.put("depthOffset", rule.depthOffset());
        }
        putText(m, "heading", rule.heading());
        if (rule.runIn()) {
            m.put("runIn", true);
        }
        if (!rule.numberMap().isEmpty()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (NumberMapping n : rule.numberMap()) {
                map.put(n.from(), n.to());
            }
            m.put("numberMap", Collections.unmodifiableMap(map));
        }
        return Collections.unmodifiableMap(m);
    }

    private static void putText(Map<String, Object> m, String key, String value) {
        String text = strip(value);
        if (!text.isEmpty()) {
            m.put(key, text);
        }
    }

    private static String strip(String s) {
        return s == null ? "" : s.strip();
    }
}
