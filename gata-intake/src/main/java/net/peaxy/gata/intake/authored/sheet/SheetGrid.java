package net.peaxy.gata.intake.authored.sheet;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * One sheet as rows of cells. Row {@code i} is spreadsheet row {@code i + 1}, blank rows included,
 * so a message can name a row as the user sees it. Rows may be shorter than the widest; a missing
 * cell is blank.
 *
 * @param name the sheet's name; null for CSV, which has none
 */
public record SheetGrid(@Nullable String name, List<List<SheetCell>> rows) {

    public SheetGrid {
        rows = rows.stream().map(List::copyOf).toList();
    }

    public long cellCount() {
        return rows.stream().mapToLong(List::size).sum();
    }
}
