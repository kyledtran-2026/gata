package local.kdt.gata.extraction.table;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * The text of a LAYOUT table: a boxed note, a stamp ("PRELIMINARY"), or a form MinerU read as a
 * table. These are text set in boxes, not data, so step 30 places this text in its section like a
 * paragraph instead of making table chunks.
 *
 * <p>Every printed row becomes one line: the header rows as printed (a one-row table is all header)
 * and then the data rows. A line holds the row's filled cells in order, each once, separated by
 * " | ", because MinerU repeats a merged cell's text into every cell it covers. A line equal to the
 * one before is dropped. A form keeps its field names ("1. PUBLICATION NUMBER | 2. VOL/PART"),
 * which is what a person searches for when looking for the form.
 *
 * <p>Pure: step 30 passes the stored header rows and rows.
 */
public final class LayoutText {

    static final String CELL_SEPARATOR = " | ";

    private LayoutText() {
    }

    /** The table's text, one line per printed row; empty when every cell is empty. */
    public static String of(List<List<String>> headerRows, List<NormalizedTable.Row> rows) {
        List<String> lines = new ArrayList<>();
        Stream.concat(headerRows.stream(), rows.stream().map(NormalizedTable.Row::cells)).forEach(cells -> {
            String line = String.join(CELL_SEPARATOR, cells.stream()
                    .map(c -> c.replace('\n', ' ').strip())
                    .filter(c -> !c.isEmpty())
                    .distinct()
                    .toList());
            if (!line.isEmpty() && (lines.isEmpty() || !lines.getLast().equals(line))) {
                lines.add(line);
            }
        });
        return String.join("\n", lines);
    }

    public static String of(NormalizedTable table) {
        return of(table.headerRows(), table.rows());
    }
}
