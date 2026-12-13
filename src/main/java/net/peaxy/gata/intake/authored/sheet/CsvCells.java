package net.peaxy.gata.intake.authored.sheet;

import java.util.regex.Pattern;

/**
 * The kind of a CSV value, which has none of its own: a CSV is all text, and the header rule needs
 * to know which values are numbers and dates. Pure and dependency-free, so it is tested on strings.
 *
 * <ul>
 * <li><b>Identifiers stay text.</b> A value with a leading zero ("00123", "0451-A") is a part
 *     number or code, whatever its digits, because a number would have lost the zero.</li>
 * <li><b>Numbers</b> may have a sign, a currency sign, thousands separators, decimals, and a
 *     percent sign: "1,234.50", "-12", "$5", "12.5%".</li>
 * <li><b>Dates</b> are ISO ("2026-12-12", with an optional time) or slashed ("12/12/2026").</li>
 * <li>"true" and "false" are booleans; everything else is text.</li>
 * </ul>
 */
public final class CsvCells {

    private static final Pattern NUMBER = Pattern.compile(
            "[-+]?(?:[$€£]\\s?)?(?:\\d{1,3}(?:,\\d{3})+|\\d+)?(?:\\.\\d+)?%?");
    private static final Pattern DATE = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}(?:[T ]\\d{2}:\\d{2}(?::\\d{2})?)?|\\d{1,2}/\\d{1,2}/\\d{2,4}");

    private CsvCells() {
    }

    public static SheetCell of(String raw) {
        String s = raw.strip();
        if (s.isEmpty()) {
            return SheetCell.BLANK;
        }
        if (s.length() > 1 && s.charAt(0) == '0' && Character.isDigit(s.charAt(1))) {
            return new SheetCell(s, SheetCell.Kind.TEXT);
        }
        if (NUMBER.matcher(s).matches() && s.chars().anyMatch(Character::isDigit)) {
            return new SheetCell(s, SheetCell.Kind.NUMBER);
        }
        if (DATE.matcher(s).matches()) {
            return new SheetCell(s, SheetCell.Kind.DATE);
        }
        if (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false")) {
            return new SheetCell(s, SheetCell.Kind.BOOLEAN);
        }
        return new SheetCell(s, SheetCell.Kind.TEXT);
    }
}
