package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.extraction.structure.AdmonitionKind;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.questions.settings.QuestionOverrides;
import net.peaxy.gata.intake.questions.settings.QuestionSettings;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Reads an extraction profile from YAML (JSON is valid YAML) and checks it completely.
 *
 * <p>The check is strict on purpose: an unknown key is an error, because in a rules file a typo
 * ("bodyTitle" for "bodyTitles") would otherwise be ignored and the rule would silently not apply.
 * Every problem is collected with its path ("structure.headings[2].pattern: ...") so one round
 * of fixes is enough. Patterns are compiled here, so a profile that parses can be used without
 * further checks.
 *
 * <p>Patterns are compiled with DOTALL, because MinerU text can contain line breaks.
 */
public final class ProfileParser {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private static final Set<SectionKind> HEADING_KINDS =
            EnumSet.of(SectionKind.CHAPTER, SectionKind.APPENDIX, SectionKind.SECTION, SectionKind.NUMBERED, SectionKind.TITLED);
    /** Longest pattern accepted; longer ones are a sign of generated or pasted text, not a rule. */
    private static final int MAX_PATTERN_LENGTH = 500;
    /** Longest column name accepted, printed or replacement; headings are short. */
    private static final int MAX_COLUMN_NAME_LENGTH = 120;

    private ProfileParser() {
    }

    public static ExtractionProfile parseYaml(String yaml, YAMLMapper mapper) {
        Object tree;
        try {
            tree = mapper.readValue(yaml, Object.class);
        } catch (JacksonException e) {
            throw new ExtractionProfileException.Invalid(List.of("not valid YAML: " + e.getOriginalMessage()));
        }
        return parse(tree);
    }

    /** Builds the profile from parsed YAML or JSON (maps, lists, strings, numbers, booleans). */
    public static ExtractionProfile parse(@Nullable Object tree) {
        Reader r = new Reader();
        ExtractionProfile profile = r.profile(tree);
        if (!r.problems.isEmpty()) {
            throw new ExtractionProfileException.Invalid(r.problems);
        }
        return profile;
    }

    /** Walks the tree, recording problems instead of stopping at the first. */
    private static final class Reader {
        final List<String> problems = new ArrayList<>();

        ExtractionProfile profile(@Nullable Object tree) {
            Map<String, Object> root = object(tree, "", Set.of("name", "description", "structure", "tables", "chunking",
                    "questions"));
            String name = string(root, "name", "", true);
            if (!name.isEmpty() && !NAME.matcher(name).matches()) {
                problem("name", "must be lowercase letters, digits, '.', '_' or '-', starting with a letter or digit");
            }
            String description = string(root, "description", "", false);
            ExtractionProfile.Structure structure = structure(root.get("structure"));
            ExtractionProfile.Tables tables = tables(root.get("tables"));
            ExtractionProfile.Chunking chunking = chunking(root.get("chunking"));
            QuestionOverrides questions = questions(root.get("questions"));
            return new ExtractionProfile(name, description, structure, tables, chunking, questions);
        }

        ExtractionProfile.Structure structure(@Nullable Object node) {
            String p = "structure";
            Map<String, Object> m = object(node, p, Set.of("headings", "bodyTitles", "unnumberedTitles", "admonitions",
                    "noise", "numbering", "pageLabels"));
            List<ExtractionProfile.HeadingRule> headings = new ArrayList<>();
            List<?> rules = list(m.get("headings"), p + ".headings");
            for (int i = 0; i < rules.size(); i++) {
                ExtractionProfile.HeadingRule rule = heading(rules.get(i), p + ".headings[" + i + "]");
                if (rule != null) {
                    headings.add(rule);
                }
            }
            List<Pattern> bodyTitles = patterns(m.get("bodyTitles"), p + ".bodyTitles");
            ExtractionProfile.UnnumberedTitles unnumbered = enumValue(m.get("unnumberedTitles"), p + ".unnumberedTitles",
                    ExtractionProfile.UnnumberedTitles.class, ExtractionProfile.UnnumberedTitles.HEADING);
            Set<AdmonitionKind> admonitions = m.containsKey("admonitions")
                    ? enumSet(m.get("admonitions"), p + ".admonitions", AdmonitionKind.class)
                    : EnumSet.allOf(AdmonitionKind.class);
            List<Pattern> noise = patterns(m.get("noise"), p + ".noise");
            Map<String, Object> numbering = object(m.get("numbering"), p + ".numbering", Set.of("prefixSequence"));
            boolean prefixSequence = bool(numbering.get("prefixSequence"), p + ".numbering.prefixSequence", false);
            ExtractionProfile.@Nullable PageLabelRules pageLabels = m.get("pageLabels") == null ? null : pageLabels(m.get("pageLabels"));
            return new ExtractionProfile.Structure(headings, bodyTitles, unnumbered, admonitions, noise, prefixSequence, pageLabels);
        }

        ExtractionProfile.@Nullable HeadingRule heading(@Nullable Object node, String p) {
            Map<String, Object> m = object(node, p, Set.of("name", "kind", "in", "pattern", "depth", "depthOffset",
                    "heading", "runIn", "numberMap"));
            int before = problems.size();
            String name = string(m, "name", p, false);
            SectionKind kind = enumValue(m.get("kind"), p + ".kind", SectionKind.class, null);
            if (kind == null) {
                problem(p + ".kind", "is required: one of " + HEADING_KINDS);
            } else if (!HEADING_KINDS.contains(kind)) {
                problem(p + ".kind", "must be one of " + HEADING_KINDS);
            }
            Set<ExtractionProfile.Source> in = m.containsKey("in")
                    ? enumSet(m.get("in"), p + ".in", ExtractionProfile.Source.class)
                    : EnumSet.of(ExtractionProfile.Source.TITLE);
            if (in.isEmpty()) {
                problem(p + ".in", "must name TITLE, PARAGRAPH, or both");
            }
            Pattern pattern = pattern(m.get("pattern"), p + ".pattern", true);
            Integer depth = integer(m.get("depth"), p + ".depth", 1, 12);
            Integer depthOffset = integer(m.get("depthOffset"), p + ".depthOffset", 0, 12);
            boolean runIn = bool(m.get("runIn"), p + ".runIn", false);
            String headingTemplate = string(m, "heading", p, false);
            Map<String, String> numberMap = stringMap(m.get("numberMap"), p + ".numberMap");

            if (pattern != null && kind != null) {
                Set<String> groups = groupNames(pattern);
                if (kind != SectionKind.TITLED && !groups.contains("number")) {
                    problem(p + ".pattern", "needs a (?<number>...) group for kind " + kind);
                }
                if (runIn && !groups.contains("rest")) {
                    problem(p + ".pattern", "needs a (?<rest>...) group when runIn is true");
                }
                if (!runIn && !groups.contains("title") && kind != SectionKind.CHAPTER && kind != SectionKind.APPENDIX
                        && kind != SectionKind.SECTION) {
                    problem(p + ".pattern", "needs a (?<title>...) group, or runIn with a (?<rest>...) group");
                }
                if (depthOffset != null && !groups.contains("parts")) {
                    problem(p + ".pattern", "needs a (?<parts>...) group when depthOffset is used");
                }
            }
            if (kind != null && kind != SectionKind.TITLED && (depth == null) == (depthOffset == null)) {
                problem(p, "needs exactly one of depth or depthOffset");
            }
            if (headingTemplate.isEmpty()) {
                if (kind == SectionKind.CHAPTER || kind == SectionKind.APPENDIX || kind == SectionKind.SECTION) {
                    problem(p + ".heading", "is required for kind " + kind + ", for example 'CHAPTER {number} {title}'");
                }
                headingTemplate = "{title}";
            }
            if (problems.size() > before || kind == null || pattern == null) {
                return null;
            }
            return new ExtractionProfile.HeadingRule(name.isEmpty() ? kind.name().toLowerCase(Locale.ROOT) : name, kind, in,
                    pattern, depth, depthOffset, headingTemplate, runIn, numberMap);
        }

        ExtractionProfile.@Nullable PageLabelRules pageLabels(Object node) {
            String p = "structure.pageLabels";
            Map<String, Object> m = object(node, p, Set.of("chapterKey", "chapterHeading", "appendixHeading"));
            Pattern key = pattern(m.get("chapterKey"), p + ".chapterKey", true);
            if (key != null && !groupNames(key).contains("key")) {
                problem(p + ".chapterKey", "needs a (?<key>...) group");
            }
            String chapter = string(m, "chapterHeading", p, false);
            String appendix = string(m, "appendixHeading", p, false);
            return key == null ? null : new ExtractionProfile.PageLabelRules(key,
                    chapter.isEmpty() ? "CHAPTER {key}" : chapter, appendix.isEmpty() ? "APPENDIX {key}" : appendix);
        }

        ExtractionProfile.Tables tables(@Nullable Object node) {
            String p = "tables";
            Map<String, Object> m = object(node, p, Set.of("columnNames"));
            Map<String, String> names = stringMap(m.get("columnNames"), p + ".columnNames");
            names.forEach((printed, name) -> {
                String at = p + ".columnNames." + printed;
                if (printed.isBlank() || name.isBlank()) {
                    problem(at, "needs a printed name and a replacement, both non-empty");
                } else if (printed.length() > MAX_COLUMN_NAME_LENGTH || name.length() > MAX_COLUMN_NAME_LENGTH) {
                    problem(at, "is longer than " + MAX_COLUMN_NAME_LENGTH + " characters");
                }
            });
            return names.isEmpty() ? ExtractionProfile.Tables.NONE : new ExtractionProfile.Tables(names);
        }

        ExtractionProfile.Chunking chunking(@Nullable Object node) {
            String p = "chunking";
            Map<String, Object> m = object(node, p, Set.of("targetTokens", "maxTokens", "overlapTokens", "exclude",
                    "tableInlineMaxRows"));
            int target = orDefault(integer(m.get("targetTokens"), p + ".targetTokens", 50, 8192), 400);
            int max = orDefault(integer(m.get("maxTokens"), p + ".maxTokens", 50, 8192), 800);
            int overlap = orDefault(integer(m.get("overlapTokens"), p + ".overlapTokens", 0, 4096), 0);
            if (target > max) {
                problem(p + ".targetTokens", "must not be larger than maxTokens");
            }
            if (overlap >= target) {
                problem(p + ".overlapTokens", "must be smaller than targetTokens");
            }
            Set<ExtractionProfile.Exclusion> exclude = m.containsKey("exclude")
                    ? enumSet(m.get("exclude"), p + ".exclude", ExtractionProfile.Exclusion.class)
                    : EnumSet.of(ExtractionProfile.Exclusion.NAVIGATION, ExtractionProfile.Exclusion.DECORATIVE_IMAGES);
            int tableRows = orDefault(integer(m.get("tableInlineMaxRows"), p + ".tableInlineMaxRows", 1, 10_000), 30);
            return new ExtractionProfile.Chunking(target, max, overlap, exclude, tableRows);
        }

        /**
         * The family's own question settings. The section and each key are optional, and nothing
         * left out gets a value here: the project's settings and then the defaults fill it in at
         * step 600 ({@code QuestionSettings.resolve}), so a family states only where it really
         * differs. {@code perChunk: 0} turns questions off for the family; an empty kind list is
         * refused, because it would also turn them off without saying so.
         */
        QuestionOverrides questions(@Nullable Object node) {
            String p = "questions";
            if (node == null) {
                return QuestionOverrides.NONE;
            }
            Map<String, Object> m = object(node, p, Set.of("perChunk", "perKind", "kinds", "minTokens"));
            Integer perChunk = integer(m.get("perChunk"), p + ".perChunk", 0, QuestionSettings.MAX_PER_CHUNK);
            Map<ChunkKind, Integer> perKind = perKind(m.get("perKind"), p + ".perKind");
            Set<ChunkKind> kinds = m.containsKey("kinds") ? enumSet(m.get("kinds"), p + ".kinds", ChunkKind.class) : null;
            Integer minTokens = integer(m.get("minTokens"), p + ".minTokens", 0, QuestionSettings.MAX_MIN_TOKENS);
            // Only an empty list: a list of unknown kinds already has a problem for each entry.
            if (m.get("kinds") instanceof List<?> listed && listed.isEmpty()) {
                problem(p + ".kinds", "must name at least one chunk kind; set perChunk: 0 to turn questions off");
                kinds = null;
            } else if (kinds != null && kinds.isEmpty()) {
                kinds = null; // every entry was unknown and has its problem; the record refuses an empty set
            }
            return new QuestionOverrides(perChunk, perKind, kinds, minTokens);
        }

        /** "perKind: {FIGURE: 5, TABLE_DESCRIPTION: 4}": kind names as in {@code kinds}, counts 0 to 20. */
        Map<ChunkKind, Integer> perKind(@Nullable Object node, String p) {
            if (node == null) {
                return Map.of();
            }
            Map<ChunkKind, Integer> out = new EnumMap<>(ChunkKind.class);
            objectAnyKeys(node, p).forEach((key, value) -> {
                String at = p + "." + key;
                ChunkKind kind = parseEnum(key, at, ChunkKind.class);
                if (value == null) {
                    problem(at, "must be a whole number");
                    return;
                }
                Integer n = integer(value, at, 0, QuestionSettings.MAX_PER_CHUNK);
                if (kind != null && n != null) {
                    out.put(kind, n);
                }
            });
            return out;
        }

        // ------------------------------------------------------------ primitives

        Map<String, Object> object(@Nullable Object node, String p, Set<String> allowed) {
            if (node == null) {
                return Map.of();
            }
            if (!(node instanceof Map<?, ?> map)) {
                problem(p, "must be a mapping");
                return Map.of();
            }
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                String key = String.valueOf(k);
                if (!allowed.contains(key)) {
                    problem(join(p, key), "unknown key; allowed: " + allowed.stream().sorted().toList());
                } else {
                    out.put(key, v);
                }
            });
            return out;
        }

        List<?> list(@Nullable Object node, String p) {
            if (node == null) {
                return List.of();
            }
            if (!(node instanceof List<?> l)) {
                problem(p, "must be a list");
                return List.of();
            }
            return l;
        }

        String string(Map<String, Object> m, String key, String p, boolean required) {
            Object v = m.get(key);
            if (v == null) {
                if (required) {
                    problem(join(p, key), "is required");
                }
                return "";
            }
            if (!(v instanceof String s)) {
                problem(join(p, key), "must be text");
                return "";
            }
            return s.strip();
        }

        @Nullable
        Pattern pattern(@Nullable Object node, String p, boolean required) {
            if (node == null) {
                if (required) {
                    problem(p, "is required");
                }
                return null;
            }
            if (!(node instanceof String s) || s.isBlank()) {
                problem(p, "must be a regular expression");
                return null;
            }
            if (s.length() > MAX_PATTERN_LENGTH) {
                problem(p, "is longer than " + MAX_PATTERN_LENGTH + " characters");
                return null;
            }
            try {
                return Pattern.compile(s, Pattern.DOTALL);
            } catch (PatternSyntaxException e) {
                problem(p, "is not a valid regular expression: " + e.getDescription() + " at index " + e.getIndex());
                return null;
            }
        }

        List<Pattern> patterns(@Nullable Object node, String p) {
            List<Pattern> out = new ArrayList<>();
            List<?> l = list(node, p);
            for (int i = 0; i < l.size(); i++) {
                Pattern pattern = pattern(l.get(i), p + "[" + i + "]", true);
                if (pattern != null) {
                    out.add(pattern);
                }
            }
            return out;
        }

        @Nullable
        Integer integer(@Nullable Object node, String p, int min, int max) {
            if (node == null) {
                return null;
            }
            if (!(node instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())) {
                problem(p, "must be a whole number");
                return null;
            }
            int v = n.intValue();
            if (v < min || v > max) {
                problem(p, "must be between " + min + " and " + max);
                return null;
            }
            return v;
        }

        boolean bool(@Nullable Object node, String p, boolean fallback) {
            if (node == null) {
                return fallback;
            }
            if (!(node instanceof Boolean b)) {
                problem(p, "must be true or false");
                return fallback;
            }
            return b;
        }

        <E extends Enum<E>> @Nullable E enumValue(@Nullable Object node, String p, Class<E> type, @Nullable E fallback) {
            if (node == null) {
                return fallback;
            }
            return parseEnum(node, p, type);
        }

        <E extends Enum<E>> Set<E> enumSet(@Nullable Object node, String p, Class<E> type) {
            Set<E> out = EnumSet.noneOf(type);
            List<?> l = list(node, p);
            for (int i = 0; i < l.size(); i++) {
                E e = parseEnum(l.get(i), p + "[" + i + "]", type);
                if (e != null) {
                    out.add(e);
                }
            }
            return out;
        }

        <E extends Enum<E>> @Nullable E parseEnum(Object node, String p, Class<E> type) {
            try {
                return Enum.valueOf(type, String.valueOf(node).strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problem(p, "'" + node + "' is not one of " + List.of(type.getEnumConstants()));
                return null;
            }
        }

        Map<String, String> stringMap(@Nullable Object node, String p) {
            Map<String, Object> m = node == null ? Map.of() : objectAnyKeys(node, p);
            Map<String, String> out = new LinkedHashMap<>();
            m.forEach((k, v) -> out.put(k, String.valueOf(v)));
            return out;
        }

        Map<String, Object> objectAnyKeys(Object node, String p) {
            if (!(node instanceof Map<?, ?> map)) {
                problem(p, "must be a mapping");
                return Map.of();
            }
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }

        void problem(String path, String message) {
            problems.add((path.isEmpty() ? "" : path + ": ") + message);
        }

        private static String join(String p, String key) {
            return p.isEmpty() ? key : p + "." + key;
        }

        private static int orDefault(@Nullable Integer v, int fallback) {
            return v == null ? fallback : v;
        }
    }

    static Set<String> groupNames(Pattern pattern) {
        return pattern.namedGroups().keySet();
    }
}
