package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.learning.induction.HeadingShape.Keyword;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A numbering scheme a document family may use, and the heading rule that finds it
 * (claude/extraction-learning-plan.md, section 5, step 3).
 *
 * <p>Induction never writes a regular expression from the data: every pattern below is fixed text
 * with a few holes for counts, a keyword and its case, following the built-in profiles (mil-std's
 * chapter-dash and letter-dash rules, generic's decimal rule). The data only decides which templates
 * a profile uses and their parameters, so every rule induction can produce is one of a small,
 * tested set.
 *
 * <p>Each template knows the shapes it covers, the sequence key of a match (for checking that
 * numbers count up), and builds its rule as the YAML tree {@code ProfileParser} reads.
 */
public sealed interface NumberingTemplate {

    /** The rule's name in the profile; also how reports name the template. */
    String name();

    /** Whether a candidate of this shape is numbered this way. */
    boolean covers(HeadingShape shape);

    /**
     * The number of a covered shape as values for sequence checks: siblings share all but the last
     * value, and a sibling continues the previous one when its last value is one higher. Letters are
     * their position in the alphabet, Roman numerals their value. Null when a value cannot be read.
     */
    int @Nullable [] key(HeadingShape shape);

    /**
     * The heading rule as a YAML tree.
     *
     * @param paragraphs the rule also applies to paragraphs, as a run-in heading ({@code in: [TITLE,
     *                   PARAGRAPH]}, {@code runIn: true}); otherwise to title blocks only
     * @param depth      the fixed depth, or the depth offset for templates whose depth comes from
     *                   their parts; see {@link #usesDepthOffset()}
     */
    Map<String, Object> rule(boolean paragraphs, int depth);

    /** Whether {@code depth} in {@link #rule} is a {@code depthOffset} (added to the number of parts). */
    boolean usesDepthOffset();

    /** The depth a person would expect by default: 1 for chapters, 2 for sections, 0 or 1 as offset. */
    int defaultDepth();

    // ---------------------------------------------------------------- templates

    /**
     * A keyword and its number: "CHAPTER 6", "APPENDIX B", "SECTION II", "ARTICLE 4".
     *
     * @param numbers which number kinds follow the keyword in this family ("N", "L", "R")
     * @param printed how the keyword is printed; null when the family mixes cases, which makes the
     *                rule ignore case
     * @param zeroAsO an "0" is the letter O misread by OCR ("APPENDIX 0"); adds {@code numberMap}
     */
    record KeywordNumber(Keyword keyword, Set<String> numbers, HeadingShape.@Nullable KeywordCase printed,
                         boolean zeroAsO) implements NumberingTemplate {

        public KeywordNumber {
            numbers = Set.copyOf(numbers);
            if (numbers.isEmpty() || !Set.of("N", "L", "R").containsAll(numbers)) {
                throw new IllegalArgumentException("numbers must be some of N, L, R: " + numbers);
            }
        }

        @Override
        public String name() {
            return keyword.name().toLowerCase(Locale.ROOT);
        }

        @Override
        public boolean covers(HeadingShape s) {
            return s.keyword() == keyword && (numbers.contains(s.code()) || zeroAsO && "0".equals(s.number()))
                    && (printed == null || printed == s.keywordCase());
        }

        @Override
        public int @Nullable [] key(HeadingShape s) {
            String n = zeroAsO && "0".equals(s.number()) ? "O" : s.number();
            // A shape reads a single I, V or X after SECTION, PART or ARTICLE as Roman ("R"); so does the key.
            Integer v = "R".equals(s.code()) ? roman(n) : value(n);
            return v == null ? null : new int[]{v};
        }

        @Override
        public Map<String, Object> rule(boolean paragraphs, int depth) {
            List<String> alternatives = new ArrayList<>();
            // Roman first, so "II" is not read as the letter I; it may be glued to its title by OCR.
            if (numbers.contains("R")) {
                alternatives.add("[IVXLC]{1,5}(?=\\b|[A-Z]{3})");
            }
            if (numbers.contains("N")) {
                alternatives.add("\\d{1,2}\\b");
            }
            if (numbers.contains("L") || zeroAsO) {
                alternatives.add((zeroAsO ? "[A-Z0]" : "[A-Z]") + "\\b");
            }
            String word = switch (printed == null ? HeadingShape.KeywordCase.TITLE : printed) {
                case UPPER -> keyword.name();
                case LOWER -> keyword.name().toLowerCase(Locale.ROOT);
                case TITLE -> keyword.name().charAt(0) + keyword.name().substring(1).toLowerCase(Locale.ROOT);
            };
            String match = printed == null ? "(?i:" + keyword.name().toLowerCase(Locale.ROOT) + ")" : word;
            Map<String, Object> rule = new LinkedHashMap<>();
            rule.put("name", name());
            rule.put("kind", switch (keyword) {
                case CHAPTER, PART, ARTICLE -> "CHAPTER";
                case APPENDIX -> "APPENDIX";
                case SECTION -> "SECTION";
            });
            rule.put("in", paragraphs ? List.of("TITLE", "PARAGRAPH") : List.of("TITLE"));
            rule.put("pattern", "^" + match + "\\s+(?<number>" + String.join("|", alternatives)
                    + ")[\\s.:\\-–]*(?<title>.*)$");
            rule.put("depth", depth);
            rule.put("heading", word + " {number} {title}");
            if (zeroAsO) {
                rule.put("numberMap", Map.of("0", "O"));
            }
            return rule;
        }

        @Override
        public boolean usesDepthOffset() {
            return false;
        }

        @Override
        public int defaultDepth() {
            return keyword == Keyword.SECTION ? 2 : 1;
        }
    }

    /**
     * Decimal numbers: "2", "2.3", "2.3.1", optionally with a period after ("1. SCOPE").
     *
     * @param minParts 1, or 2 when single numbers are something else in this family (steps, notes)
     * @param maxParts the most parts seen
     */
    record Decimal(int minParts, int maxParts) implements NumberingTemplate {

        static final Pattern CODE = Pattern.compile("N(?:\\.N)*\\.?");

        public Decimal {
            if (minParts < 1 || maxParts < minParts || maxParts > 8) {
                throw new IllegalArgumentException("parts must be 1 <= min <= max <= 8: " + minParts + ", " + maxParts);
            }
        }

        @Override
        public String name() {
            return "decimal";
        }

        @Override
        public boolean covers(HeadingShape s) {
            return s.keyword() == null && CODE.matcher(s.code()).matches() && s.parts().size() >= minParts
                    && s.parts().size() <= maxParts && s.follow() == HeadingShape.Follow.UPPER;
        }

        @Override
        public int @Nullable [] key(HeadingShape s) {
            return digits(s.parts());
        }

        @Override
        public Map<String, Object> rule(boolean paragraphs, int depthOffset) {
            String parts = "\\d{1,3}(?:\\.\\d{1,3}){" + (minParts - 1) + "," + (maxParts - 1) + "}";
            return numbered(name(), "^(?<number>(?<parts>" + parts + "))\\.?\\s+", paragraphs, depthOffset, true);
        }

        @Override
        public boolean usesDepthOffset() {
            return true;
        }

        @Override
        public int defaultDepth() {
            return 0;
        }
    }

    /**
     * Chapter-paragraph numbers: "6-4.", "6-4.1"; the chapter before the dash, the parts after it.
     *
     * @param maxParts the most parts seen after the dash
     */
    record ChapterDash(int maxParts) implements NumberingTemplate {

        static final Pattern CODE = Pattern.compile("N-N(?:\\.N)*\\.?");

        public ChapterDash {
            if (maxParts < 1 || maxParts > 8) {
                throw new IllegalArgumentException("maxParts must be 1 to 8: " + maxParts);
            }
        }

        @Override
        public String name() {
            return "paragraph";
        }

        @Override
        public boolean covers(HeadingShape s) {
            return s.keyword() == null && CODE.matcher(s.code()).matches() && s.parts().size() - 1 <= maxParts
                    && startsLikeAHeading(s);
        }

        @Override
        public int @Nullable [] key(HeadingShape s) {
            return digits(s.parts());
        }

        @Override
        public Map<String, Object> rule(boolean paragraphs, int depthOffset) {
            String parts = "\\d{1,3}(?:\\.\\d{1,3}){0," + (maxParts - 1) + "}";
            return numbered(name(), "^(?<number>\\d{1,2}-(?<parts>" + parts + "))\\.?\\s+", paragraphs, depthOffset,
                    false);
        }

        @Override
        public boolean usesDepthOffset() {
            return true;
        }

        @Override
        public int defaultDepth() {
            return 1;
        }
    }

    /**
     * Appendix-paragraph numbers: "B-3.", "A-1.2", "FP-2.". A single part needs its period, so "RS-485
     * interface" is not a heading.
     *
     * @param maxParts the most parts seen after the dash, at least 2 (one part is always allowed with its period)
     */
    record LetterDash(int maxParts) implements NumberingTemplate {

        static final Pattern CODE = Pattern.compile("L-N(?:(?:\\.N)+\\.?|\\.)");

        public LetterDash {
            if (maxParts < 2 || maxParts > 8) {
                throw new IllegalArgumentException("maxParts must be 2 to 8: " + maxParts);
            }
        }

        @Override
        public String name() {
            return "lettered-paragraph";
        }

        @Override
        public boolean covers(HeadingShape s) {
            return s.keyword() == null && CODE.matcher(s.code()).matches() && s.parts().size() - 1 <= maxParts
                    && startsLikeAHeading(s);
        }

        @Override
        public int @Nullable [] key(HeadingShape s) {
            Integer letter = value(s.parts().getFirst());
            int[] rest = digits(s.parts().subList(1, s.parts().size()));
            if (letter == null || rest == null) {
                return null;
            }
            int[] key = new int[rest.length + 1];
            key[0] = letter;
            System.arraycopy(rest, 0, key, 1, rest.length);
            return key;
        }

        @Override
        public Map<String, Object> rule(boolean paragraphs, int depthOffset) {
            String parts = "\\d{1,3}(?:\\.\\d{1,3}){1," + (maxParts - 1) + "}|\\d{1,3}(?=\\.)";
            return numbered(name(), "^(?<number>[A-Z]{1,2}-(?<parts>" + parts + "))\\.?\\s+", paragraphs,
                    depthOffset, false);
        }

        @Override
        public boolean usesDepthOffset() {
            return true;
        }

        @Override
        public int defaultDepth() {
            return 1;
        }
    }

    /**
     * Parenthesized numbers, for legal and specification text: "(a)", "(1)".
     *
     * @param letters lower-case letters; otherwise digits
     */
    record Parenthesized(boolean letters) implements NumberingTemplate {

        @Override
        public String name() {
            return letters ? "lettered-clause" : "numbered-clause";
        }

        @Override
        public boolean covers(HeadingShape s) {
            return s.keyword() == null && s.code().equals(letters ? "(l)" : "(N)") && s.follow() == HeadingShape.Follow.UPPER;
        }

        @Override
        public int @Nullable [] key(HeadingShape s) {
            Integer v = letters ? value(s.number()) : Integer.valueOf(s.number());
            return v == null ? null : new int[]{v};
        }

        @Override
        public Map<String, Object> rule(boolean paragraphs, int depth) {
            Map<String, Object> rule = new LinkedHashMap<>();
            rule.put("name", name());
            rule.put("kind", "NUMBERED");
            rule.put("in", paragraphs ? List.of("TITLE", "PARAGRAPH") : List.of("TITLE"));
            rule.put("pattern", "^\\((?<number>" + (letters ? "[a-z]" : "\\d{1,2}") + ")\\)\\s+(?=\\p{Lu})"
                    + (paragraphs ? "(?<rest>.+)$" : "(?<title>.+)$"));
            rule.put("depth", depth);
            if (paragraphs) {
                rule.put("runIn", true);
            }
            return rule;
        }

        @Override
        public boolean usesDepthOffset() {
            return false;
        }

        @Override
        public int defaultDepth() {
            return 3;
        }
    }

    // ---------------------------------------------------------------- helpers

    /**
     * A NUMBERED rule from its number prefix. Titles take the text after the number as the title;
     * run-in rules take it as {@code rest}, which the builder splits into title and body at the first
     * sentence end. The text must start like a heading: a capital (any script) or an opening bracket.
     *
     * @param upperOnly decimal numbers are followed by a capital only, as in generic, since "(" after a
     *                  bare number is more often a quantity than a heading
     */
    private static Map<String, Object> numbered(String name, String prefix, boolean paragraphs, int depthOffset,
                                                boolean upperOnly) {
        String start = upperOnly ? "(?=\\p{Lu})" : "(?=[\\p{Lu}(\\[])";
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", name);
        rule.put("kind", "NUMBERED");
        rule.put("in", paragraphs ? List.of("TITLE", "PARAGRAPH") : List.of("TITLE"));
        rule.put("pattern", prefix + start + (paragraphs ? "(?<rest>.+)$" : "(?<title>.+)$"));
        rule.put("depthOffset", depthOffset);
        if (paragraphs) {
            rule.put("runIn", true);
        }
        return rule;
    }

    /** A capital or an opening bracket after the number, as the dash templates' patterns require. */
    private static boolean startsLikeAHeading(HeadingShape s) {
        return s.follow() == HeadingShape.Follow.UPPER
                || s.follow() == HeadingShape.Follow.OTHER && (s.rest().startsWith("(") || s.rest().startsWith("["));
    }

    private static int @Nullable [] digits(List<String> parts) {
        int[] out = new int[parts.size()];
        for (int i = 0; i < out.length; i++) {
            String p = parts.get(i);
            if (p.isEmpty() || !p.chars().allMatch(Character::isDigit)) {
                return null;
            }
            out[i] = Integer.parseInt(p);
        }
        return out;
    }

    /**
     * A number token's value: digits as written, Roman numerals of two or more letters by value, and
     * single letters (or two, as in "FP") by their position in the alphabet. A single I, V or X is a
     * letter here; a shape coded {@code R} is read with {@link #roman}. Null when unreadable.
     */
    static @Nullable Integer value(String token) {
        if (token.isEmpty()) {
            return null;
        }
        if (token.chars().allMatch(Character::isDigit)) {
            return Integer.parseInt(token);
        }
        String upper = token.toUpperCase(Locale.ROOT);
        if (upper.length() > 1 && upper.matches("[IVXLC]+")) {
            return roman(upper);
        }
        if (upper.matches("[A-Z]{1,2}")) {
            int v = 0;
            for (char c : upper.toCharArray()) {
                v = v * 26 + (c - 'A' + 1);
            }
            return v;
        }
        return null;
    }

    static int roman(String s) {
        Map<Character, Integer> values = Map.of('I', 1, 'V', 5, 'X', 10, 'L', 50, 'C', 100);
        int total = 0;
        for (int i = 0; i < s.length(); i++) {
            int v = values.get(s.charAt(i));
            int next = i + 1 < s.length() ? values.get(s.charAt(i + 1)) : 0;
            total += v < next ? -v : v;
        }
        return total;
    }

    /** Every template kind once, with the widest parameters, for counting which shapes a family uses. */
    static List<NumberingTemplate> probes() {
        List<NumberingTemplate> probes = new ArrayList<>();
        for (Keyword k : Keyword.values()) {
            probes.add(new KeywordNumber(k, Set.of("N", "L", "R"), null, false));
        }
        probes.add(new Decimal(1, 6));
        probes.add(new ChapterDash(7));
        probes.add(new LetterDash(7));
        probes.add(new Parenthesized(true));
        probes.add(new Parenthesized(false));
        return probes;
    }
}
