package net.peaxy.gata.intake.extraction.structure;

import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text rules every extraction profile shares: admonition labels, continuation titles, captions
 * misread as titles, noise, procedure steps, and splitting a run-in heading from its body. They
 * describe how MinerU renders any document, not a document family, so profiles do not repeat them.
 */
public final class TextRules {

    /** Longer "titles" are paragraphs MinerU misclassified. */
    public static final int MAX_TITLE_LENGTH = 250;

    // "ADANGER": the warning triangle in front of the word is read as an "A".
    private static final Pattern ADMONITION_LABEL = Pattern.compile(
            "^(?:A(?=[A-Z]{3}))?(?i:(danger|warning|caution|notes?|important|attention|tip))\\s*[:.!]?$");
    private static final Pattern ADMONITION_INLINE = Pattern.compile(
            "^(?:A(?=[A-Z]{3}))?(?i:(danger|warning|caution|note|important|attention|tip))\\s*:\\s*(\\S.*)$", Pattern.DOTALL);
    private static final Pattern CONTINUATION = Pattern.compile(
            "^(.*?)[\\s\\-–—:]*\\(?\\s*\\b(?i:continued|cont'?d|con\\s?'?\\s?t)\\s*\\)?\\.?\\s*$");
    private static final Pattern BLANK_PAGE = Pattern.compile("(?i)^(?:this\\s+page\\s+)?intentionally\\s+left\\s+blank\\.?$");
    private static final Pattern INDEX_LETTER = Pattern.compile("^[A-Z]$");
    // Column headers of contents pages and of the list of warnings: "Table", "Page", "Page 6-272".
    private static final Pattern COLUMN_HEADER = Pattern.compile("(?i)^(?:tables?|figures?|chapter/paragraph|page(?:\\s+[\\w-]{0,8}\\d[\\w-]{0,8})?)$");
    private static final Pattern NO_LETTERS = Pattern.compile("^[^\\p{L}]*$");
    // "a. Remove ...", "(1) Install ...", "b) ...": steps, which MinerU sometimes calls titles.
    private static final Pattern STEP = Pattern.compile("^(?:\\(?[a-z]{1,2}[.)]|\\(\\d{1,2}\\)|\\(?[a-z]\\))\\s*\\S");
    private static final Set<String> ABBREVIATIONS = Set.of(
            "no", "nos", "fig", "figs", "para", "paras", "vol", "ref", "refs", "approx", "e.g", "i.e", "etc",
            "inc", "corp", "co", "ltd", "vs", "assy", "qty", "dwg", "rev", "sht", "pt", "max", "min", "std", "mfr");

    private TextRules() {
    }

    public static Optional<LineRole> noise(String text) {
        if (text.isBlank()) {
            return Optional.of(new LineRole.Noise("blank"));
        }
        if (BLANK_PAGE.matcher(text).matches()) {
            return Optional.of(new LineRole.Noise("blank page"));
        }
        if (INDEX_LETTER.matcher(text).matches()) {
            return Optional.of(new LineRole.Noise("index letter"));
        }
        if (COLUMN_HEADER.matcher(text).matches()) {
            return Optional.of(new LineRole.Noise("column header"));
        }
        if (NO_LETTERS.matcher(text).matches()) {
            return Optional.of(new LineRole.Noise("no letters"));
        }
        return Optional.empty();
    }

    public static Optional<LineRole> admonition(String text) {
        Matcher label = ADMONITION_LABEL.matcher(text);
        if (label.matches()) {
            return Optional.of(new LineRole.Admonition(AdmonitionKind.fromLabel(label.group(1)), ""));
        }
        Matcher inline = ADMONITION_INLINE.matcher(text);
        if (inline.matches()) {
            return Optional.of(new LineRole.Admonition(AdmonitionKind.fromLabel(inline.group(1)), inline.group(2).strip()));
        }
        return Optional.empty();
    }

    public static Optional<LineRole> continuation(String text) {
        Matcher m = CONTINUATION.matcher(text);
        return m.matches() ? Optional.of(new LineRole.Continuation(m.group(1).strip())) : Optional.empty();
    }

    public static Optional<LineRole> captionLine(String text) {
        Caption caption = Caption.parse(text);
        return caption.kind() != null ? Optional.of(new LineRole.CaptionLine(caption)) : Optional.empty();
    }

    public static boolean isStep(String text) {
        return STEP.matcher(text).find();
    }

    /**
     * Splits "General Information. The following ..." into title "General Information" and body
     * "The following ...": the title ends at the first period followed by a space, unless the
     * period ends an abbreviation such as "No." A title of only the number is used when no period
     * comes within {@code MAX_TITLE_LENGTH} characters, so a paragraph is never mistaken for a title.
     *
     * @return {title, body}; either may be empty
     */
    public static String[] splitRunIn(String text) {
        String t = text.strip();
        int limit = Math.min(t.length(), MAX_TITLE_LENGTH);
        for (int i = 1; i < limit; i++) {
            if (t.charAt(i) != '.') {
                continue;
            }
            boolean endOfWord = i + 1 == t.length() || Character.isWhitespace(t.charAt(i + 1));
            if (!endOfWord || isAbbreviation(t, i)) {
                continue;
            }
            return new String[]{t.substring(0, i).strip(), t.substring(i + 1).strip()};
        }
        return t.length() <= MAX_TITLE_LENGTH ? new String[]{t, ""} : new String[]{"", t};
    }

    private static boolean isAbbreviation(String t, int dot) {
        int start = dot;
        while (start > 0 && (Character.isLetter(t.charAt(start - 1)) || t.charAt(start - 1) == '.')) {
            start--;
        }
        return ABBREVIATIONS.contains(t.substring(start, dot).toLowerCase());
    }

    /** Title text after the common checks; null when the remaining rules should decide. */
    public static Optional<LineRole> sharedTitleRules(String text) {
        return noise(text)
                .or(() -> admonition(text))
                .or(() -> continuation(text))
                .or(() -> captionLine(text));
    }

    public static LineRole titledOrBody(String text) {
        if (isStep(text) || text.length() > MAX_TITLE_LENGTH) {
            return LineRole.BODY;
        }
        String title = text.endsWith(".") ? text.substring(0, text.length() - 1).strip() : text;
        return new LineRole.Heading(SectionKind.TITLED, 0, null, title, "");
    }
}
