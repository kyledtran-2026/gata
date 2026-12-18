package net.peaxy.gata.intake.extraction.table;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns a stored LAYOUT table (a form, a title block, a page laid out in boxes) into plain text that
 * step 400 places in its section like a paragraph.
 *
 * <p>One line per printed row, header rows first, each line holding the row's filled cells once,
 * separated by " | ": MinerU repeats a merged cell in every column it spans, and a box layout has no
 * columns worth naming. A line equal to the one before is dropped for the same reason. A form keeps
 * its field names ("1. PUBLICATION NUMBER | 2. VOL/PART"), which is what a person searching for the
 * form types.
 */
public final class LayoutText {

    private LayoutText() {
    }

    public static String render(List<List<String>> headerRows, List<NormalizedTable.Row> rows) {
        List<String> lines = new ArrayList<>();
        headerRows.forEach(r -> add(lines, r));
        rows.forEach(r -> add(lines, r.cells()));
        return String.join("\n", lines);
    }

    private static void add(List<String> lines, List<String> cells) {
        Set<String> distinct = new LinkedHashSet<>();
        for (String c : cells) {
            String v = c.replace('\n', ' ').strip();
            if (!v.isEmpty()) {
                distinct.add(v);
            }
        }
        if (distinct.isEmpty()) {
            return;
        }
        String line = String.join(" | ", distinct);
        if (lines.isEmpty() || !lines.getLast().equals(line)) {
            lines.add(line);
        }
    }
}