package local.kdt.gata.extraction.table;

import local.kdt.gata.common.util.StringCleaner;
import local.kdt.gata.extraction.structure.Caption;
import local.kdt.gata.extraction.structure.StructuredDocument;
import local.kdt.gata.extraction.structure.Unit;
import local.kdt.gata.extraction.table.TableCandidate.FigureRef;
import local.kdt.gata.extraction.table.TableCandidate.Part;
import local.kdt.gata.extraction.table.TableCandidate.PartStatus;
import local.kdt.gata.extraction.table.TableCandidate.Signals;
import local.kdt.gata.mineru.content.Block;
import local.kdt.gata.mineru.content.ContentList;
import local.kdt.gata.mineru.content.ElementRef;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Sorts every table-like element of a document into a {@link TableCategory}, before any model call,
 * so each category can take its own path: real tables to description and chunking, incomplete ones
 * to re-extraction first, drawing tables to their figure, layout boxes to the text.
 *
 * <p>Input is the structure step 30 builds (so multi-page tables are already joined and captions
 * read as titles are attached), the content list it was built from (for figures and footers per
 * page), and step 25's image results (for images the vision model saw as tables). Nothing here
 * reads storage, so the rules can be tested and previewed on their own.
 *
 * <p>Rules for a MinerU table, in order; the first that applies decides:
 *
 * <ol>
 * <li>Three or more drawing title-block terms (DWG NO, SHEET, SCALE, CAGE, ...) in a table of at most
 *     {@value #TITLE_BLOCK_MAX_ROWS} rows: DRAWING, whatever else is on the page. One or two terms
 *     occur in ordinary tables (a revision table has REV and APPROVED).</li>
 * <li>A "Figure ..." caption: DRAWING.</li>
 * <li>A "Table ..." caption: a real table. The label is the document saying so, and it is what the
 *     text cites, so it outweighs every layout signal below.</li>
 * <li>Uncaptioned on a foldout page (label FP-n or FO-n): DRAWING.</li>
 * <li>Uncaptioned on a page whose footer names a figure: DRAWING. Foldout volumes print the figure
 *     title in the footer of an uncaptioned drawing.</li>
 * <li>Uncaptioned on a page where a non-decorative image or chart covers at least
 *     {@value #LARGE_FIGURE_PAGE_FRACTION} of the page: DRAWING, as the legend or parts list of
 *     that drawing.</li>
 * <li>One row or one column: LAYOUT. Uncaptioned only, because a captioned table is real at any size.</li>
 * <li>Otherwise a real table: REAL_INCOMPLETE when a page has no rows, else REAL_COMPLETE.</li>
 * </ol>
 *
 * <p>An image block becomes IMAGE_TABLE when step 25 described it as a non-decorative TABLE.
 */
public final class TableClassifier {

    static final double LARGE_FIGURE_PAGE_FRACTION = 0.15;
    static final int TITLE_BLOCK_MIN_TERMS = 3;
    static final int TITLE_BLOCK_MAX_ROWS = 15;
    static final Pattern FOLDOUT_LABEL = Pattern.compile("^F[OP]-\\d+$");

    /** Words of a drawing title block, each counted once however often it occurs. */
    private static final Map<String, Pattern> TITLE_BLOCK_TERMS = titleBlockTerms();

    static final String NO_IMAGE_HINTS = "Step 25 has not finished for this run, so tables that MinerU read as"
            + " images are not counted.";

    private TableClassifier() {
    }

    /**
     * @param images          step 25's result per image element index
     * @param imagesDescribed step 25 has finished for the run; without it, image tables cannot be found
     */
    public static TableClassification classify(ContentList list, StructuredDocument doc, Map<Integer, ImageHint> images,
                                               boolean imagesDescribed) {
        Map<Integer, String> breadcrumbs = breadcrumbs(doc);
        Map<Integer, PageFacts> pages = pageFacts(list, images);
        List<TableCandidate> out = new ArrayList<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            for (Unit unit : path.section().units()) {
                if (unit instanceof Unit.Table t) {
                    out.add(table(t, doc, pages, breadcrumbs));
                }
            }
        }
        list.blocks()
                .filter(b -> b instanceof Block.Image || b instanceof Block.Chart)
                .filter(b -> images.containsKey(b.ref().elementIndex()) && images.get(b.ref().elementIndex()).isTable())
                .map(b -> imageTable(b, doc, breadcrumbs))
                .forEach(out::add);
        out.sort(Comparator.comparingInt(TableCandidate::elementIndex));
        return TableClassification.of(out, imagesDescribed ? List.of() : List.of(NO_IMAGE_HINTS));
    }

    // ---------------------------------------------------------------- tables

    private static TableCandidate table(Unit.Table t, StructuredDocument doc, Map<Integer, PageFacts> pages,
                                        Map<Integer, String> breadcrumbs) {
        int page = t.firstPage();
        PageFacts facts = pages.getOrDefault(page, PageFacts.EMPTY);
        String label = doc.pageLabel(page);
        Caption caption = t.caption();
        Signals signals = new Signals(
                caption.kind() == Caption.Kind.TABLE,
                caption.kind() == Caption.Kind.FIGURE,
                FOLDOUT_LABEL.matcher(label).matches(),
                facts.footerFigure() != null,
                facts.largeFigure() != null,
                titleBlockTerms(t));

        List<String> reasons = new ArrayList<>();
        TableCategory category;
        FigureRef figure = null;
        if (signals.titleBlockTerms().size() >= TITLE_BLOCK_MIN_TERMS && t.table().rowCount() <= TITLE_BLOCK_MAX_ROWS) {
            category = TableCategory.DRAWING;
            reasons.add("Drawing title-block terms in the cells: " + String.join(", ", signals.titleBlockTerms()));
            figure = facts.figureRef();
        } else if (signals.figureCaption()) {
            category = TableCategory.DRAWING;
            reasons.add("Captioned as a figure: " + caption.text());
            figure = facts.figureRef();
        } else if (signals.tableCaption()) {
            reasons.add("Captioned as a table: " + caption.text());
            category = realCategory(t, doc, reasons);
        } else if (signals.foldoutPage()) {
            category = TableCategory.DRAWING;
            reasons.add("Uncaptioned on foldout page " + label);
            figure = facts.figureRef();
        } else if (signals.figureTitleFooter()) {
            category = TableCategory.DRAWING;
            reasons.add("Uncaptioned on a page whose footer names a figure: " + facts.footerFigure());
            figure = facts.figureRef();
        } else if (signals.largeFigureOnPage()) {
            category = TableCategory.DRAWING;
            reasons.add("Uncaptioned on the same page as a drawing covering %.0f%% of the page"
                    .formatted(facts.largeFigure().ref().bbox().pageFraction() * 100));
            figure = facts.figureRef();
        } else if (!t.table().isEmpty() && (t.table().rowCount() <= 1 || t.table().columnCount() <= 1)) {
            category = TableCategory.LAYOUT;
            reasons.add("Uncaptioned with %d row(s) and %d column(s)".formatted(t.table().rowCount(), t.table().columnCount()));
        } else {
            reasons.add("Uncaptioned, with no drawing on the page");
            category = realCategory(t, doc, reasons);
        }

        List<Part> parts = t.parts().stream()
                .map(p -> new Part(p.ref().elementIndex(), p.ref().pageIdx(), doc.pageLabel(p.ref().pageIdx()),
                        p.ref().bbox(), p.imagePath(), status(p.status()), null))
                .toList();
        return new TableCandidate(category, TableCandidate.Source.TABLE_BLOCK, t.refs().getFirst().elementIndex(),
                caption.isEmpty() ? null : caption.text(), breadcrumbs.get(t.refs().getFirst().elementIndex()),
                parts.stream().map(Part::pageLabel).distinct().toList(), t.table().rowCount(),
                t.table().columnCount(), parts, signals, reasons, figure);
    }

    private static TableCategory realCategory(Unit.Table t, StructuredDocument doc, List<String> reasons) {
        if (t.complete()) {
            return TableCategory.REAL_COMPLETE;
        }
        String missing = t.parts().stream()
                .filter(p -> p.status() == Unit.TablePart.Status.NOT_EXTRACTED)
                .map(p -> doc.pageLabel(p.ref().pageIdx()))
                .distinct()
                .collect(Collectors.joining(", "));
        reasons.add("No rows on page(s) " + missing);
        return TableCategory.REAL_INCOMPLETE;
    }

    private static PartStatus status(Unit.TablePart.Status s) {
        return switch (s) {
            case EXTRACTED -> PartStatus.EXTRACTED;
            case MERGED_INTO_FIRST -> PartStatus.MERGED_INTO_FIRST;
            case NOT_EXTRACTED -> PartStatus.NOT_EXTRACTED;
        };
    }

    static List<String> titleBlockTerms(Unit.Table t) {
        if (t.table().isEmpty()) {
            return List.of();
        }
        String cells = t.table().rows().stream().flatMap(List::stream).collect(Collectors.joining("\n"));
        return TITLE_BLOCK_TERMS.entrySet().stream()
                .filter(e -> e.getValue().matcher(cells).find())
                .map(Map.Entry::getKey)
                .toList();
    }

    // ---------------------------------------------------------------- images

    private static TableCandidate imageTable(Block b, StructuredDocument doc, Map<Integer, String> breadcrumbs) {
        ElementRef ref = b.ref();
        String imagePath = switch (b) {
            case Block.Image img -> img.imagePath();
            case Block.Chart c -> c.imagePath();
            default -> throw new IllegalArgumentException("Not an image block: " + b);
        };
        String caption = StringCleaner.clean(switch (b) {
            case Block.Image img -> img.caption().plain();
            case Block.Chart c -> c.caption().plain();
            default -> "";
        });
        String label = doc.pageLabel(ref.pageIdx());
        Part part = new Part(ref.elementIndex(), ref.pageIdx(), label, ref.bbox(), imagePath, PartStatus.IMAGE_ONLY, null);
        return new TableCandidate(TableCategory.IMAGE_TABLE, TableCandidate.Source.IMAGE_BLOCK, ref.elementIndex(),
                caption.isEmpty() ? null : caption, breadcrumbs.get(ref.elementIndex()), List.of(label), 0, 0,
                List.of(part), Signals.NONE, List.of("MinerU image that step 25 described as a table"), null);
    }

    // ---------------------------------------------------------------- page facts

    /**
     * What a page holds besides its tables.
     *
     * @param largeFigure  the largest non-decorative image or chart covering enough of the page, if any
     * @param footerFigure the figure title printed in the page footer, if any
     */
    private record PageFacts(@Nullable Block largeFigure, @Nullable String footerFigure) {

        static final PageFacts EMPTY = new PageFacts(null, null);

        @Nullable FigureRef figureRef() {
            if (largeFigure == null) {
                return null;
            }
            String path = largeFigure instanceof Block.Image img ? img.imagePath()
                    : largeFigure instanceof Block.Chart c ? c.imagePath() : null;
            String own = largeFigure instanceof Block.Image img ? img.caption().plain()
                    : largeFigure instanceof Block.Chart c ? c.caption().plain() : "";
            String caption = own.isBlank() ? footerFigure : StringCleaner.clean(own);
            return new FigureRef(largeFigure.ref().elementIndex(), path, caption);
        }
    }

    private static Map<Integer, PageFacts> pageFacts(ContentList list, Map<Integer, ImageHint> images) {
        Map<Integer, PageFacts> out = new HashMap<>();
        for (ContentList.Page page : list.pages()) {
            Block largest = null;
            String footer = null;
            for (Block b : page.blocks()) {
                switch (b) {
                    case Block.Image img when drawing(img, images) -> largest = larger(largest, img);
                    case Block.Chart c when drawing(c, images) -> largest = larger(largest, c);
                    case Block.PageFurniture f when f.kind() == Block.FurnitureKind.FOOTER -> {
                        Caption c = Caption.parse(StringCleaner.clean(f.text().plain()));
                        if (footer == null && c.kind() == Caption.Kind.FIGURE) {
                            footer = c.text();
                        }
                    }
                    default -> {
                    }
                }
            }
            if (largest != null || footer != null) {
                out.put(page.pageIdx(), new PageFacts(largest, footer));
            }
        }
        return out;
    }

    /** An image or chart large enough to be a drawing, unless step 25 called it decorative or a table. */
    private static boolean drawing(Block b, Map<Integer, ImageHint> images) {
        ImageHint hint = images.get(b.ref().elementIndex());
        if (hint != null && (hint.decorative() || hint.isTable())) {
            return false;
        }
        return b.ref().bbox().pageFraction() >= LARGE_FIGURE_PAGE_FRACTION;
    }

    private static Block larger(@Nullable Block current, Block candidate) {
        return current == null || candidate.ref().bbox().pageFraction() > current.ref().bbox().pageFraction()
                ? candidate : current;
    }

    // ---------------------------------------------------------------- helpers

    /** Breadcrumb of the section holding each element; elements at the top of the document are absent. */
    private static Map<Integer, String> breadcrumbs(StructuredDocument doc) {
        Map<Integer, String> out = new HashMap<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            String crumb = path.breadcrumb();
            if (crumb.isEmpty()) {
                continue;
            }
            for (Unit unit : path.section().units()) {
                for (ElementRef ref : unit.refs()) {
                    out.put(ref.elementIndex(), crumb);
                }
            }
        }
        return out;
    }

    private static Map<String, Pattern> titleBlockTerms() {
        Map<String, Pattern> terms = new LinkedHashMap<>();
        terms.put("DWG NO", Pattern.compile("(?i)\\bD(?:WG|RAWING)\\.?\\s*(?:NO\\b|NUMBER\\b)"));
        terms.put("SHEET", Pattern.compile("(?i)\\b(?:SHEET|SHT)\\b"));
        terms.put("SCALE", Pattern.compile("(?i)\\bSCALE\\b"));
        terms.put("CAGE", Pattern.compile("(?i)\\bCAGE\\b|\\bCODE\\s+IDENT\\b|\\bFSCM\\b"));
        terms.put("REV", Pattern.compile("(?i)(?:^|\\n)REV\\.?(?:$|\\n)|\\bREVISION\\b"));
        terms.put("DRAWN", Pattern.compile("(?i)\\b(?:DRAWN|DRN)\\b"));
        terms.put("CHECKED", Pattern.compile("(?i)\\b(?:CHECKED|CHK|CHKD)\\b"));
        terms.put("APPROVED", Pattern.compile("(?i)\\b(?:APPROVED|APPD|APVD)\\b"));
        terms.put("TOLERANCES", Pattern.compile("(?i)\\bUNLESS\\s+OTHERWISE\\s+SPECIFIED\\b|\\bTOLERANCES\\b"));
        return terms;
    }
}
