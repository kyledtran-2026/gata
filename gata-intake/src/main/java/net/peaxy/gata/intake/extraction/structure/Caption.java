package net.peaxy.gata.intake.extraction.structure;

import org.jspecify.annotations.Nullable;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A table or figure caption with its parts parsed out, so references in the text ("see Table 6-4",
 * "Figure 6-1, Sheet 2") can be matched to the element and multi-sheet figures grouped.
 *
 * @param text      the caption as printed
 * @param kind      TABLE or FIGURE when the caption starts with "Table ..." or "Figure ..."
 * @param number    the label's number, for example "6-4", "FO-45", "F.1", "3"
 * @param sheet     n of "(Sheet n of m)"
 * @param sheets    m of "(Sheet n of m)"
 * @param continued the caption says the element continues from an earlier page
 */
public record Caption(String text, @Nullable Kind kind, @Nullable String number, @Nullable Integer sheet,
                      @Nullable Integer sheets, boolean continued) {

    public enum Kind {
        TABLE,
        FIGURE
    }

    public static final Caption NONE = new Caption("", null, null, null, null, false);

    private static final Pattern LABEL = Pattern.compile(
            "^(Table|TABLE|Figure|FIGURE|Fig\\.)\\s+((?:[A-Z]{1,2}[-.]?)?\\d+(?:[-.]\\d+)*)(?=$|[\\s.:,)-])");
    private static final Pattern SHEET = Pattern.compile("\\(\\s*Sheet\\s+(\\d+)\\s+of\\s+(\\d+)\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTINUED = Pattern.compile(
            "(?i)(?:\\bcontinued\\b|\\bcont'?d\\b|\\bcon\\s?'?\\s?t\\b)");

    public static Caption parse(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return NONE;
        }
        String t = text.strip();
        Kind kind = null;
        String number = null;
        Matcher m = LABEL.matcher(t);
        if (m.find()) {
            kind = m.group(1).toUpperCase().startsWith("T") ? Kind.TABLE : Kind.FIGURE;
            number = m.group(2);
        }
        Integer sheet = null;
        Integer sheets = null;
        Matcher s = SHEET.matcher(t);
        if (s.find()) {
            sheet = Integer.valueOf(s.group(1));
            sheets = Integer.valueOf(s.group(2));
        }
        return new Caption(t, kind, number, sheet, sheets, CONTINUED.matcher(t).find());
    }

    public boolean isEmpty() {
        return text.isEmpty();
    }

    /** Whether this caption labels the same table or figure as {@code other} ("Table 7-3" twice). */
    public boolean sameLabel(Caption other) {
        return kind != null && kind == other.kind && number != null && number.equals(other.number);
    }
}
