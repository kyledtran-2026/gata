package local.kdt.gata.common.util;

import java.util.regex.Pattern;

/**
 * Cleans text extracted from documents before it is chunked, summarized, or embedded.
 *
 * <p>Leading indentation is kept, because Markdown (MinerU's output format) uses it for nested
 * lists and code blocks. One blank line between paragraphs is kept, because chunking uses it as a
 * boundary.
 */
public final class StringCleaner {

    private static final Pattern LINE_BREAKS = Pattern.compile("\\r\\n?");
    // Vertical tab and form feed (PDF page breaks) separate text, so they become line breaks.
    private static final Pattern BREAK_CONTROLS = Pattern.compile("[\\x0B\\x0C\\u2028\\u2029]");
    // Other control characters, the soft hyphen, zero-width characters, and the byte order mark carry no text.
    private static final Pattern INVISIBLE = Pattern.compile(
            "[\\x00-\\x08\\x0E-\\x1F\\x7F\\u00AD\\u200B-\\u200D\\u2060\\uFEFF]");
    private static final Pattern NON_BREAKING_SPACE = Pattern.compile("[\\u00A0\\u202F]");
    private static final Pattern TRAILING_SPACE = Pattern.compile("[ \\t]+$", Pattern.MULTILINE);
    private static final Pattern EXTRA_BLANK_LINES = Pattern.compile("\\n{3,}");
    private static final Pattern LEADING_BLANK_LINES = Pattern.compile("\\A(?:[ \\t]*\\n)+");

    private StringCleaner() {
    }

    /** All cleaning steps: invisible characters, ligatures, then whitespace. Null becomes "". */
    public static String clean(String text) {
        return normalizeWhitespace(expandLigatures(removeInvisible(text)));
    }

    /**
     * Line endings become \n, trailing spaces are removed from each line, runs of blank lines
     * become one blank line, and blank lines at the start and whitespace at the end are removed.
     */
    public static String normalizeWhitespace(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String s = LINE_BREAKS.matcher(text).replaceAll("\n");
        s = NON_BREAKING_SPACE.matcher(s).replaceAll(" ");
        s = TRAILING_SPACE.matcher(s).replaceAll("");
        s = EXTRA_BLANK_LINES.matcher(s).replaceAll("\n\n");
        s = LEADING_BLANK_LINES.matcher(s).replaceAll("");
        return s.stripTrailing();
    }

    /**
     * Removes characters that are invisible but break matching: "pres­sure" (soft hyphen)
     * becomes "pressure", so it matches a search for "pressure".
     */
    public static String removeInvisible(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String s = BREAK_CONTROLS.matcher(text).replaceAll("\n");
        return INVISIBLE.matcher(s).replaceAll("");
    }

    /**
     * Replaces typographic ligatures (common in PDF text) with plain letters: "ﬁlter" becomes
     * "filter". Full NFKC normalization is not used, because it also turns "m²" into "m2" and
     * "½" into "1⁄2", which changes technical values.
     */
    public static String expandLigatures(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder out = null;
        for (int i = 0; i < text.length(); i++) {
            String replacement = switch (text.charAt(i)) {
                case 'ﬀ' -> "ff";
                case 'ﬁ' -> "fi";
                case 'ﬂ' -> "fl";
                case 'ﬃ' -> "ffi";
                case 'ﬄ' -> "ffl";
                case 'ﬅ', 'ﬆ' -> "st";
                default -> null;
            };
            if (replacement != null && out == null) {
                out = new StringBuilder(text.length() + 8).append(text, 0, i);
            }
            if (out != null) {
                if (replacement != null) {
                    out.append(replacement);
                } else {
                    out.append(text.charAt(i));
                }
            }
        }
        return out == null ? text : out.toString();
    }
}
