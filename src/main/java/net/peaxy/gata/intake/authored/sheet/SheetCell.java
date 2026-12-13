package net.peaxy.gata.intake.authored.sheet;

import java.util.Objects;

/**
 * One cell of a sheet: the text a person sees, and what kind of value it is.
 *
 * <p>The kind is what the header rule ({@link SheetTables}) compares: a header row names its
 * columns in text, while the rows under it hold numbers and dates. In a workbook the kind comes
 * from the cell type; in CSV it is inferred from the text ({@link CsvGrid}).
 */
public record SheetCell(String text, Kind kind) {

    public enum Kind { TEXT, NUMBER, DATE, BOOLEAN, BLANK }

    public static final SheetCell BLANK = new SheetCell("", Kind.BLANK);

    public SheetCell {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(kind, "kind");
    }

    public static SheetCell text(String text) {
        return text.isBlank() ? BLANK : new SheetCell(text.strip(), Kind.TEXT);
    }

    public boolean blank() {
        return kind == Kind.BLANK;
    }

    /** Numbers and dates: what data rows hold and header rows do not. */
    public boolean typed() {
        return kind == Kind.NUMBER || kind == Kind.DATE;
    }
}
