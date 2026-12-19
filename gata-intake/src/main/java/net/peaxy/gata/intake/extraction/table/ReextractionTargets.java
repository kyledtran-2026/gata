package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which table pages step 310 reads again, and why. Pure: it takes the classification and the
 * normalized MinerU grids, so the selection can be tested and previewed without a model.
 *
 * <ul>
 * <li><b>Missing rows.</b> The pages of a real table that MinerU left without rows
 *     ({@code NOT_EXTRACTED}) or rendered as an image ({@code IMAGE_ONLY}). When the rest of the
 *     table is reliable, each page gets its column names, so the page comes back with the same
 *     columns.</li>
 * <li><b>Image tables.</b> The one image of an {@code IMAGE_TABLE}.</li>
 * <li><b>Unreliable tables.</b> Every page of a real or drawing table whose MinerU grid has a
 *     ColumnMismatch or CollapsedHeader issue. The whole table is read, not only the bad pages: a
 *     re-read page next to MinerU's pages can split columns differently, and step 320 uses the
 *     re-read table only when it comes out reliable as a whole. Layout boxes are left alone; a
 *     form's long instruction line looks like a collapsed header but is not a problem.</li>
 * </ul>
 *
 * <p><b>Column names of an unreliable table.</b> A table that is unreliable only because its pages
 * differ in width has a readable header: the first page's, which is the width the mismatch is
 * measured against. Every page, the first included, is read with those column names, so every
 * page is held to the same width. Without them the first page is read with its own header and no
 * fixed width, and a first page that prints more values side by side in some rows than in others
 * (the display variations of the HMI controls tables) is rejected, and with it the header the
 * later pages would have been given. A table with a collapsed header has no names to give; its
 * first page is read with its own header and passes it on to the pages after it.
 *
 * <p>Pages without a usable image path cannot be read and are left out. Targets come grouped by table,
 * pages in order, because step 310 reads a table's first page before the others and gives its
 * header to the pages after it.
 */
public final class ReextractionTargets {

    /** Why a page is read again (gata_table_extractions.reason). */
    @Catalogued(name = "tablePageReason", description = "Why step 310 read a table page again.",
            columns = "gata_table_extractions.reason")
    public enum Reason implements CodedValue {

        MISSING_ROWS("Missing rows",
                "A page of a real table that MinerU left without rows or rendered as an image."),
        IMAGE_TABLE("Image table",
                "The image of a table that MinerU read as an image, read as a table."),
        UNRELIABLE("Unreliable grid",
                "A page of a table whose MinerU grid has a column mismatch or a collapsed header; every page of the table is read.");

        private final String label;
        private final String description;

        Reason(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    /**
     * One page to read.
     *
     * @param tableElement element index of the table's first part, its key in gata_tables
     * @param columns      the table's column names to give the model; empty when the page's own
     *                     header, or the table's first page read in the same job, names them
     */
    public record Target(int tableElement, TableCandidate.Part part, Reason reason, @Nullable String caption,
                         @Nullable String sectionPath, List<String> columns) {
        public Target {
            columns = List.copyOf(columns);
        }
    }

    private ReextractionTargets() {
    }

    /**
     * @param grids the normalized MinerU grid of each table by its element index; absent for image tables
     * @return targets by table element index, tables and pages in document order
     */
    public static Map<Integer, List<Target>> select(List<TableCandidate> tables, Map<Integer, NormalizedTable> grids) {
        Map<Integer, List<Target>> out = new LinkedHashMap<>();
        for (TableCandidate c : tables) {
            List<Target> targets = forTable(c, grids.get(c.elementIndex()));
            if (!targets.isEmpty()) {
                out.put(c.elementIndex(), targets);
            }
        }
        return out;
    }

    static List<Target> forTable(TableCandidate c, @Nullable NormalizedTable grid) {
        boolean unreliable = grid != null && !grid.reliable();
        List<Target> out = new ArrayList<>();
        switch (c.category()) {
            case IMAGE_TABLE -> c.parts().forEach(p -> add(out, c, p, Reason.IMAGE_TABLE, List.of()));
            case REAL_COMPLETE, REAL_INCOMPLETE, DRAWING -> {
                if (unreliable) {
                    List<String> columns = trustedColumns(grid);
                    for (TableCandidate.Part p : c.parts()) {
                        add(out, c, p, missing(p) ? Reason.MISSING_ROWS : Reason.UNRELIABLE, columns);
                    }
                } else {
                    List<String> columns = grid == null || grid.rows().isEmpty() ? List.of() : grid.columns();
                    c.parts().stream().filter(ReextractionTargets::missing)
                            .forEach(p -> add(out, c, p, Reason.MISSING_ROWS, columns));
                }
            }
            case LAYOUT -> {
            }
        }
        return out;
    }

    /**
     * Column names of an unreliable MinerU grid that can be given to the model: those of a grid
     * whose header is readable and that has rows; none for a collapsed header.
     */
    static List<String> trustedColumns(NormalizedTable grid) {
        return grid.headerCollapsed() || grid.rows().isEmpty() ? List.of() : grid.columns();
    }

    /** A page with no rows of its own and none merged into another part. */
    static boolean missing(TableCandidate.Part p) {
        return p.status() == TableCandidate.PartStatus.NOT_EXTRACTED || p.status() == TableCandidate.PartStatus.IMAGE_ONLY;
    }

    /**
     * A relative path that stays under the run's MinerU prefix, the rule step 300 applies to image
     * paths: never absolute, never with "..", never with a backslash.
     */
    static boolean safePath(@Nullable String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String p = path.strip();
        return !p.startsWith("/") && !p.contains("..") && !p.contains("\\");
    }

    private static void add(List<Target> out, TableCandidate c, TableCandidate.Part p, Reason reason,
                            List<String> columns) {
        if (!safePath(p.imagePath())) {
            return;
        }
        out.add(new Target(c.elementIndex(), p, reason, c.caption(), c.sectionPath(), columns));
    }
}
