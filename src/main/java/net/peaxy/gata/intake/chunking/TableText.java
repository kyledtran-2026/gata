package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.table.NormalizedTable;

import java.util.ArrayList;
import java.util.List;

/**
 * A stored table as a GFM table, for tables small enough to stay in their section's text. Written
 * from the normalized grid (named columns, repaired rows) rather than MinerU's HTML, so an inline
 * table reads the same as its row chunks would.
 */
final class TableText {

    private TableText() {
    }

    static String gfm(List<String> columns, List<NormalizedTable.Row> rows) {
        int width = Math.max(columns.size(), rows.stream().mapToInt(r -> r.cells().size()).max().orElse(0));
        if (width == 0) {
            return "";
        }
        List<String> header = new ArrayList<>(width);
        for (int c = 0; c < width; c++) {
            header.add(c < columns.size() && !columns.get(c).isBlank() ? columns.get(c) : "Column " + (c + 1));
        }
        StringBuilder out = new StringBuilder();
        line(out, header);
        out.append('|').append(" --- |".repeat(width)).append('\n');
        for (NormalizedTable.Row r : rows) {
            List<String> cells = new ArrayList<>(r.cells());
            while (cells.size() < width) {
                cells.add("");
            }
            line(out, cells);
        }
        return out.toString().strip();
    }

    private static void line(StringBuilder out, List<String> cells) {
        out.append('|');
        for (String c : cells) {
            out.append(' ').append(c.replace('\n', ' ').replace("|", "\\|").strip()).append(" |");
        }
        out.append('\n');
    }
}
