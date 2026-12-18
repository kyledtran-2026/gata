package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.table.NormalizedTable;
import net.peaxy.gata.intake.extraction.table.TableCategory;
import net.peaxy.gata.intake.extraction.table.TableDescription;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What earlier steps stored for a run that chunks are built from: tables (step 320, with the pages
 * step 310 read again) and image descriptions (step 300). Read up front by ChunkSourceRepository, so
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
     * @param skipReason         why step 320 did not describe it (INCOMPLETE, NO_ROWS, ...); null when described or pending
     * @param description        the description when step 320 wrote one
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

        /** Whether some page of the table has no rows (step 320 skipped its description as INCOMPLETE). */
        public boolean incomplete() {
            return "INCOMPLETE".equals(skipReason);
        }
    }

    /**
     * A row of gata_images that step 300 described.
     *
     * @param decorative step 300 judged it an icon or ornament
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

    /**
     * What step 300 wrote for an uploaded image (png, jpg), which it describes as element 0. Unlike
     * {@link #images}, it keeps skipped and failed rows too, so step 400 can say why the image got no chunk.
     *
     * @param status     DESCRIBED, SKIPPED, or FAILED, as in gata_images.status
     * @param skipReason why step 300 did not send the image to the model (TOO_SMALL, ...), for SKIPPED
     * @param described  the description when DESCRIBED; null otherwise
     */
    public record UploadedImage(String status, @Nullable String skipReason, @Nullable StoredImage described) {

        /**
         * Why the image gets no chunk; null when it gets one. The same cases in which a figure inside
         * a document gets no FIGURE chunk.
         */
        public @Nullable String noChunkReason() {
            if (described == null) {
                return "FAILED".equals(status)
                        ? "its description failed in step 300; a FAILED refresh from step 300 retries it"
                        : "step 300 skipped it" + (skipReason == null ? "" : " (" + skipReason + ")");
            }
            if (described.decorative()) {
                return "step 300 judged it decorative";
            }
            if (described.description().isEmpty()) {
                return "step 300 wrote an empty description";
            }
            return null;
        }
    }

    public @Nullable StoredTable table(int firstElementIndex) {
        return tables.get(firstElementIndex);
    }

    public @Nullable StoredImage image(int elementIndex) {
        return images.get(elementIndex);
    }
}
