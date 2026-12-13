package net.peaxy.gata.intake.common.util;

import java.text.Normalizer;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Cleans text extracted from documents before it is chunked, summarized, or embedded.
 *
 * <p>Always applied: invisible characters removed, typographic ligatures expanded, line endings,
 * non-breaking spaces, trailing spaces, and blank lines normalized. Applied as configured
 * ({@link TextNormalization}, {@code gata.text.*}, all on by default): hyphen look-alikes,
 * typographic spaces, and NFC.
 *
 * <p>Leading indentation is kept, because Markdown (MinerU's output format) uses it for nested
 * lists and code blocks. One blank line between paragraphs is kept, because chunking uses it as a
 * boundary.
 *
 * <p>The configured normalization is held statically, like the class's other rules, because the
 * cleaner is called from static code throughout extraction (structure building, table grids);
 * {@link TextNormalizationConfig} sets it once at startup. Tests that need another setting call
 * {@link #clean(String, TextNormalization)}.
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

    private static volatile TextNormalization normalization = TextNormalization.DEFAULT;

    private StringCleaner() {
    }

    /** Sets the normalization {@link #clean(String)} applies; called once at startup. */
    public static void configure(TextNormalization settings) {
        normalization = Objects.requireNonNull(settings, "settings");
    }

    public static TextNormalization normalization() {
        return normalization;
    }

    /** All cleaning steps with the configured normalization. Null becomes "". */
    public static String clean(String text) {
        return clean(text, normalization);
    }

    /**
     * Invisible characters first (a zero-width joiner between a letter and its accent would stop
     * NFC from composing them), then ligatures, then NFC and the look-alike characters, and
     * whitespace last, so spaces made by the mapping are trimmed with the others.
     */
    public static String clean(String text, TextNormalization settings) {
        return normalizeWhitespace(normalizeCharacters(expandLigatures(removeInvisible(text)), settings));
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

    /** {@link #normalizeCharacters(String, TextNormalization)} with the configured normalization. */
    public static String normalizeCharacters(String text) {
        return normalizeCharacters(text, normalization);
    }

    /**
     * NFC, hyphen look-alikes, and typographic spaces, as the settings say (see
     * {@link TextNormalization}). Nothing else changes, so it also suits text whose layout matters,
     * such as a table cell. Returns the same string when nothing was changed.
     */
    public static String normalizeCharacters(String text, TextNormalization settings) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String s = settings.nfc() && !Normalizer.isNormalized(text, Normalizer.Form.NFC)
                ? Normalizer.normalize(text, Normalizer.Form.NFC) : text;
        if (!settings.hyphens() && !settings.spaces()) {
            return s;
        }
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char mapped = c;
            if (settings.hyphens() && isHyphenLookAlike(c)) {
                mapped = '-';
            } else if (settings.spaces() && isTypographicSpace(c)) {
                mapped = ' ';
            }
            if (mapped != c && out == null) {
                out = new StringBuilder(s.length()).append(s, 0, i);
            }
            if (out != null) {
                out.append(mapped);
            }
        }
        return out == null ? s : out.toString();
    }

    static boolean isHyphenLookAlike(char c) {
        return c == '‐' || c == '‑' || c == '‒' || c == '−' || c == '﹣' || c == '－';
    }

    static boolean isTypographicSpace(char c) {
        return (c >= ' ' && c <= ' ') || c == ' ' || c == ' ' || c == '　';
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
