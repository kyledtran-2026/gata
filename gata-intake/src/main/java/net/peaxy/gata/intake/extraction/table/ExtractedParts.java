package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Puts the pages step 310 read into a table and normalizes it, for step 320. Pure.
 *
 * <p>A re-read page goes to {@link TableNormalizer} as an EXTRACTED part, as if MinerU had read it:
 * its grid has the same shape as MinerU's HTML, so the normalizer's repairs apply to it unchanged.
 * Which pages were re-read is kept in gata_table_extractions, so the table row needs no column
 * for it.
 *
 * <ol>
 * <li><b>Filled.</b> Every page without MinerU rows takes its re-read grid when there is one. An
 *     image table is built from its one image this way. A page without a re-read grid stays
 *     without rows, and the table is not complete.</li>
 * <li><b>Replaced.</b> When the filled table is unreliable and every page was re-read, the table is
 *     built from the re-read grids alone, and used if that comes out reliable with at least
 *     {@value #MIN_REPLACED_ROW_PERCENT}% of the filled table's rows, and at least one. Otherwise
 *     the filled table stands, MinerU's rows and their issues included: a reliable table from one
 *     source beats a mix, and an unreliable re-read is no better than MinerU's. A table without
 *     rows has no issues, so "reliable" alone would let an empty re-read replace a table that has
 *     its rows, only marked unreliable; the row count keeps that from happening.</li>
 * </ol>
 *
 * <p><b>Header.</b> The normalizer finds a MinerU table's header rows itself. A table whose header
 * is known (an authored table: its first row, by the GFM syntax or by step 210's check) is given the
 * count instead, so a first data row that looks like a heading is never taken into the header.
 */
public final class ExtractedParts {

    /** A re-read table replaces the filled one only with at least this share of its rows. */
    static final int MIN_REPLACED_ROW_PERCENT = 50;

    /** {@code headerRows} value meaning "find the header rows", as for MinerU's tables. */
    public static final int FIND_HEADER = -1;

    /**
     * @param grid             the normalized table
     * @param reextractedPages pages whose rows came from step 310, in page order
     * @param complete         every page has rows: no part is left without them
     */
    public record Result(NormalizedTable grid, List<Integer> reextractedPages, boolean complete) {
        public Result {
            reextractedPages = List.copyOf(reextractedPages);
        }
    }

    private ExtractedParts() {
    }

    /** A MinerU table, whose header rows the normalizer finds. */
    public static Result build(TableCandidate c, Unit.@Nullable Table unit, Map<Integer, List<List<String>>> grids,
                               Map<String, String> columnNames) {
        return build(c, unit, grids, columnNames, FIND_HEADER);
    }

    /**
     * @param unit        the MinerU table; null for an image table
     * @param grids       re-read grids by element index of the page's block
     * @param columnNames the extraction profile's column names, as for {@link TableNormalizer}
     * @param headerRows  how many leading rows are the header; {@link #FIND_HEADER} to find out
     */
    public static Result build(TableCandidate c, Unit.@Nullable Table unit, Map<Integer, List<List<String>>> grids,
                               Map<String, String> columnNames, int headerRows) {
        Caption caption = unit != null ? unit.caption() : Caption.parse(c.caption());
        String footnote = unit != null ? unit.footnote() : "";
        HtmlTable joined = unit != null ? unit.table() : HtmlTable.empty();

        List<Unit.TablePart> filled = new ArrayList<>();
        List<Integer> filledPages = new ArrayList<>();
        boolean complete = true;
        for (TableCandidate.Part p : c.parts()) {
            Unit.TablePart own = own(unit, p);
            List<List<String>> grid = grids.get(p.elementIndex());
            if (ReextractionTargets.missing(p) || own == null) {
                if (grid != null && !grid.isEmpty()) {
                    filled.add(reread(p, grid));
                    filledPages.add(p.pageIdx());
                } else {
                    filled.add(new Unit.TablePart(ref(p), p.imagePath(), Unit.TablePart.Status.NOT_EXTRACTED,
                            HtmlTable.empty()));
                    complete = false;
                }
            } else {
                filled.add(own);
            }
        }
        NormalizedTable filledGrid = TableNormalizer.normalize(new Unit.Table(caption, footnote, joined, filled),
                headerRows, columnNames);

        boolean everyPageReread = c.parts().stream()
                .allMatch(p -> grids.get(p.elementIndex()) != null && !grids.get(p.elementIndex()).isEmpty());
        if (!filledGrid.reliable() && c.category() != TableCategory.LAYOUT && everyPageReread
                && filledPages.size() < c.parts().size()) {
            List<Unit.TablePart> reread = c.parts().stream().map(p -> reread(p, grids.get(p.elementIndex()))).toList();
            NormalizedTable rereadGrid = TableNormalizer.normalize(new Unit.Table(caption, footnote, joined, reread),
                    headerRows, columnNames);
            if (replaces(rereadGrid, filledGrid)) {
                return new Result(rereadGrid, c.parts().stream().map(TableCandidate.Part::pageIdx).toList(), true);
            }
        }
        return new Result(filledGrid, filledPages, complete);
    }

    /**
     * Whether a table built from re-read pages alone replaces the filled one: reliable, with rows,
     * and at least {@value #MIN_REPLACED_ROW_PERCENT}% as many as the filled table.
     */
    static boolean replaces(NormalizedTable reread, NormalizedTable filled) {
        int rows = reread.rows().size();
        return reread.reliable() && rows > 0 && rows * 100 >= filled.rows().size() * MIN_REPLACED_ROW_PERCENT;
    }

    /** MinerU's own part for a page of the candidate; null for a page MinerU gave only as an image. */
    private static Unit.@Nullable TablePart own(Unit.@Nullable Table unit, TableCandidate.Part p) {
        if (unit == null) {
            return null;
        }
        return unit.parts().stream()
                .filter(u -> u.ref().elementIndex() == p.elementIndex())
                .findFirst()
                .orElse(null);
    }

    private static Unit.TablePart reread(TableCandidate.Part p, List<List<String>> grid) {
        return new Unit.TablePart(ref(p), p.imagePath(), Unit.TablePart.Status.EXTRACTED, HtmlTable.of(grid));
    }

    private static ElementRef ref(TableCandidate.Part p) {
        return new ElementRef(p.pageIdx(), p.elementIndex(), p.bbox());
    }
}
