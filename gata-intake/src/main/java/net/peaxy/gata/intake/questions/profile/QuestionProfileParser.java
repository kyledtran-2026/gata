package net.peaxy.gata.intake.questions.profile;

import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads a question profile from YAML (JSON is valid YAML) and checks it completely.
 *
 * <p>Strict in the same way as the extraction profile parser: an unknown key is an error, because
 * a typo ("example" for "examples") would otherwise be dropped without a word and the profile
 * would silently lose its examples. Every problem is collected with its path, so one round of
 * fixes is enough.
 */
public final class QuestionProfileParser {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private static final Set<String> KEYS = Set.of("name", "description", "audience", "examples");

    private QuestionProfileParser() {
    }

    public static QuestionProfile parseYaml(String yaml, YAMLMapper mapper) {
        Object tree;
        try {
            tree = mapper.readValue(yaml, Object.class);
        } catch (JacksonException e) {
            throw new QuestionProfileException.Invalid(List.of("not valid YAML: " + e.getOriginalMessage()));
        }
        return parse(tree);
    }

    /** Builds the profile from parsed YAML or JSON (maps, lists, strings). */
    public static QuestionProfile parse(@Nullable Object tree) {
        List<String> problems = new ArrayList<>();
        Map<String, Object> root = root(tree, problems);

        String name = text(root, "name", true, problems);
        if (!name.isEmpty() && !NAME.matcher(name).matches()) {
            problems.add("name: must be 1 to 64 lowercase letters, digits, '.', '_' or '-', starting with a letter or digit");
        }
        String description = text(root, "description", false, problems);
        if (description.length() > QuestionProfile.MAX_DESCRIPTION_CHARS) {
            problems.add("description: is longer than " + QuestionProfile.MAX_DESCRIPTION_CHARS + " characters");
        }
        String audience = text(root, "audience", true, problems);
        if (audience.length() > QuestionProfile.MAX_AUDIENCE_CHARS) {
            problems.add("audience: is " + audience.length() + " characters; at most " + QuestionProfile.MAX_AUDIENCE_CHARS
                    + ". Describe who asks and how; the rules for the questions are fixed and need no repeating");
        }
        List<String> examples = examples(root.get("examples"), problems);

        if (!problems.isEmpty()) {
            throw new QuestionProfileException.Invalid(problems);
        }
        return new QuestionProfile(name, description, audience, examples);
    }

    private static Map<String, Object> root(@Nullable Object tree, List<String> problems) {
        if (tree == null) {
            problems.add("the profile is empty");
            return Map.of();
        }
        if (!(tree instanceof Map<?, ?> map)) {
            problems.add("the profile must be a mapping with name, description, audience, and examples");
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        map.forEach((k, v) -> {
            String key = String.valueOf(k);
            if (KEYS.contains(key)) {
                out.put(key, v);
            } else {
                problems.add(key + ": unknown key; allowed: " + KEYS.stream().sorted().toList());
            }
        });
        return out;
    }

    private static String text(Map<String, Object> root, String key, boolean required, List<String> problems) {
        Object v = root.get(key);
        if (v == null) {
            if (required) {
                problems.add(key + ": is required");
            }
            return "";
        }
        if (!(v instanceof String s)) {
            problems.add(key + ": must be text");
            return "";
        }
        String text = s.strip();
        if (required && text.isEmpty()) {
            problems.add(key + ": must not be empty");
        }
        return text;
    }

    private static List<String> examples(@Nullable Object node, List<String> problems) {
        if (node == null) {
            return List.of();
        }
        if (!(node instanceof List<?> list)) {
            problems.add("examples: must be a list of questions");
            return List.of();
        }
        if (list.size() > QuestionProfile.MAX_EXAMPLES) {
            problems.add("examples: has " + list.size() + " questions; at most " + QuestionProfile.MAX_EXAMPLES);
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            String at = "examples[" + i + "]";
            if (!(list.get(i) instanceof String s) || s.isBlank()) {
                problems.add(at + ": must be a non-empty question");
                continue;
            }
            String example = s.strip().replaceAll("\\s+", " ");
            if (example.length() > QuestionProfile.MAX_EXAMPLE_CHARS) {
                problems.add(at + ": is longer than " + QuestionProfile.MAX_EXAMPLE_CHARS + " characters");
            } else if (!seen.add(example.toLowerCase(Locale.ROOT))) {
                problems.add(at + ": repeats an earlier example");
            } else {
                out.add(example);
            }
        }
        return out;
    }
}
