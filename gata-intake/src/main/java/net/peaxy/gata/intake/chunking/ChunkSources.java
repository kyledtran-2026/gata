package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.table.NormalizedTable;
import net.peaxy.gata.intake.extraction.table.TableCategory;
import net.peaxy.gata.intake.extraction.table.TableDescription;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What earlier steps stored for a run that chunks are built from: tables (step 27, with the pages
 * step 26 read again) and image descriptions (step 25). Read up front by ChunkSourceRepository, so
 * the {@link Chunker} itself needs no database and can be tested on hand-built documents.
 *
 * @param tables tables by the element index of their first part, the key of the structure's table units
 * @param images described images by element index
 */
public record ChunkSources(Map<Integer, StoredTable> tables, Map<Integer, StoredImage> images) {

    public static final ChunkSources NONE = new ChunkSources(Map.of(), Map.of());

    public ChunkSources {
        tables = Map.copyOf(tables);
        images = Map.copyOf(images);
    }

    /**
     * A row of gata_tables with its rows.
     *
     * @param figureElementIndex the drawing a DRAWING table belongs to
     * @param headerCollapsed    MinerU fused the header into one cell; the rows are not usable
     * @param skipReason         why step 27 did not describe it (INCOMPLETE, NO_ROWS, ...); null when described or pending
     * @param description        the description when step 27 wrote one
     */
    public record StoredTable(UUID id, int elementIndex, List<Integer> elementIndexes, TableCategory category,
                              @Nullable String label, @Nullable String caption, @Nullable String sectionPath,
                              int firstPageIdx, int lastPageIdx, List<String> pageLabels,
                              @Nullable Integer figureElementIndex, List<String> columns,
                              List<List<String>> headerRows, List<String> titles, List<NormalizedTable.Row> rows,
                              boolean headerCollapsed, @Nullable String skipReason,
                              @Nullable TableDescription description) {

        public StoredTable {
            elementIndexes = List.copyOf(elementIndexes);
            pageLabels = List.copyOf(pageLabels);
            columns = List.copyOf(columns);
            headerRows = headerRows.stream().map(List::copyOf).toList();
            titles = List.copyOf(titles);
            rows = List.copyOf(rows);
        }

        /**
         * How chunks name the table: its caption ("Table 7-8 Platform Parts"), the label when the
         * caption lacks it, or for an uncaptioned table a fallback with its page. A table of a
         * document without pages (an authored file: an uncaptioned Markdown table) is named by its
         * section instead ("Table in Torque values"), because "page 1" would point nowhere.
         */
        public String name() {
            String c = caption == null ? "" : caption.strip();
            if (!c.isEmpty()) {
                return label != null && !c.toLowerCase().startsWith(label.toLowerCase()) ? label + " " + c : c;
            }
            if (label != null && !label.isBlank()) {
                return label;
            }
            String kind = category == TableCategory.DRAWING ? "Drawing table" : "Table";
            if (pageLabels.isEmpty()) {
                String section = sectionPath == null ? "" : sectionPath.strip();
                int last = section.lastIndexOf(" > ");
                return section.isEmpty() ? kind : kind + " in " + (last < 0 ? section : section.substring(last + 3));
            }
            return kind + " on page " + pageLabels.getFirst();
        }

        /** Whether some page of the table has no rows (step 27 skipped its description as INCOMPLETE). */
        public boolean incomplete() {
            return "INCOMPLETE".equals(skipReason);
        }
    }

    /**
     * A row of gata_images that step 25 described.
     *
     * @param decorative step 25 judged it an icon or ornament
     * @param labels     callouts and other labels read in the image
     */
    public record StoredImage(int elementIndex, boolean decorative, String title, String description,
                              String visibleText, List<String> labels) {

        public StoredImage {
            title = title == null ? "" : title.strip();
            description = description == null ? "" : description.strip();
            visibleText = visibleText == null ? "" : visibleText.strip();
            labels = labels == null ? List.of() : List.copyOf(labels);
        }
    }

    public @Nullable StoredTable table(int firstElementIndex) {
        return tables.get(firstElementIndex);
    }

    public @Nullable StoredImage image(int elementIndex) {
        return images.get(elementIndex);
    }
}
