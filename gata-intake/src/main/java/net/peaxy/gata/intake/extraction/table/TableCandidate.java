package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.mineru.content.BBox;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Function;

/**
 * One table-like element of a document and the category it was given, with the facts behind it.
 * A table that continues over several pages is one candidate with one part per page.
 *
 * @param elementIndex element index of the first part, the table's key in later steps
 * @param caption      caption as printed, if any
 * @param sectionPath  breadcrumb of the section the table is in; null at the top of the document
 * @param pages        printed page labels of the parts
 * @param rows         rows MinerU extracted, over all parts (0 for an image)
 * @param columns      columns of the extracted grid (0 for an image)
 * @param reasons      why the category was chosen, in the order the rules were applied
 * @param figure       the drawing a DRAWING table belongs to, when one is on the same page
 */
public record TableCandidate(TableCategory category, Source source, int elementIndex, @Nullable String caption,
                             @Nullable String sectionPath, List<String> pages, int rows, int columns,
                             List<Part> parts, Signals signals, List<String> reasons, @Nullable FigureRef figure) {

    public TableCandidate {
        pages = List.copyOf(pages);
        parts = List.copyOf(parts);
        reasons = List.copyOf(reasons);
    }

    /** Which MinerU block type the candidate came from. */
    @Catalogued(name = "tableCandidateSource", description = "Which MinerU block a table candidate came from.")
    public enum Source implements CodedValue {

        TABLE_BLOCK("Table block",
                "A block MinerU recognized as a table."),
        IMAGE_BLOCK("Image block",
                "An image block that holds a table.");

        private final String label;
        private final String description;

        Source(String label, String description) {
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

    /** What MinerU delivered for one page of the candidate. */
    @Catalogued(name = "tablePartStatus", description = "What MinerU delivered for one page of a table.")
    public enum PartStatus implements CodedValue {

        /** HTML with rows. */
        EXTRACTED("Extracted",
                "MinerU delivered HTML with rows."),
        /** No HTML because MinerU moved these rows into the first page's HTML. */
        MERGED_INTO_FIRST("Merged into first page",
                "No HTML, because MinerU moved these rows into the first page's HTML."),
        /** No HTML and the rows are nowhere else; only the table image exists. */
        NOT_EXTRACTED("Not extracted",
                "No HTML and the rows are nowhere else; only the table image exists."),
        /** An image block: there never was HTML. */
        IMAGE_ONLY("Image only",
                "An image block: there never was HTML.");

        private final String label;
        private final String description;

        PartStatus(String label, String description) {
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
     * One page of a candidate.
     *
     * @param bbox      position on the page (0..1000), for reading the region from the source PDF
     * @param imagePath MinerU's image of this part, under the run's {@code mineru/} prefix
     * @param probe     what the source PDF and image say about this part; set only when probed
     */
    public record Part(int elementIndex, int pageIdx, String pageLabel, BBox bbox, @Nullable String imagePath,
                       PartStatus status, @Nullable PartProbe probe) {

        public boolean missingRows() {
            return status == PartStatus.NOT_EXTRACTED || status == PartStatus.IMAGE_ONLY;
        }

        Part withProbe(@Nullable PartProbe probe) {
            return new Part(elementIndex, pageIdx, pageLabel, bbox, imagePath, status, probe);
        }
    }

    /**
     * The layout facts the rules look at, all reported so the rules can be checked and tuned.
     *
     * @param tableCaption      the caption is a "Table ..." label
     * @param figureCaption     the caption is a "Figure ..." label
     * @param foldoutPage       the first part's page label is a foldout label (FP-3, FO-12)
     * @param figureTitleFooter the first part's page footer names a figure
     * @param largeFigureOnPage a non-decorative image or chart covers a large share of the first part's page
     * @param titleBlockTerms   drawing title-block words found in the cells
     */
    public record Signals(boolean tableCaption, boolean figureCaption, boolean foldoutPage, boolean figureTitleFooter,
                          boolean largeFigureOnPage, List<String> titleBlockTerms) {

        public Signals {
            titleBlockTerms = List.copyOf(titleBlockTerms);
        }

        static final Signals NONE = new Signals(false, false, false, false, false, List.of());
    }

    /** A drawing on the page, by element index, with its caption or footer title. */
    public record FigureRef(int elementIndex, @Nullable String imagePath, @Nullable String caption) {
    }

    /** Parts whose rows have to be read some other way: the work for re-extraction. */
    public List<Part> partsToExtract() {
        if (category != TableCategory.REAL_INCOMPLETE && category != TableCategory.IMAGE_TABLE) {
            return List.of();
        }
        return parts.stream().filter(Part::missingRows).toList();
    }

    /** This candidate with a probe result on every part that needs extraction. */
    TableCandidate withProbes(Function<Part, PartProbe> probe) {
        List<Part> toExtract = partsToExtract();
        if (toExtract.isEmpty()) {
            return this;
        }
        List<Part> probed = parts.stream()
                .map(p -> toExtract.contains(p) ? p.withProbe(probe.apply(p)) : p)
                .toList();
        return new TableCandidate(category, source, elementIndex, caption, sectionPath, pages, rows, columns, probed,
                signals, reasons, figure);
    }
}
