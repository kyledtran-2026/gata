package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.common.util.StringCleaner;
import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.TableCandidate.FigureRef;
import net.peaxy.gata.intake.extraction.table.TableCandidate.Part;
import net.peaxy.gata.intake.extraction.table.TableCandidate.PartStatus;
import net.peaxy.gata.intake.extraction.table.TableCandidate.Signals;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Sorts every table-like element of a document into a {@link TableCategory}, before any model call,
 * so each category can take its own path: real tables to description and chunking, incomplete ones
 * to re-extraction first, drawing tables to their figure, layout boxes to the text.
 *
 * <p>Input is the structure step 400 builds (so multi-page tables are already joined and captions
 * MinerU misplaced are on their blocks), the content list it was built from (for figures and
 * footers per page), and step 300's image results (for images the vision model saw as tables).
 * Nothing here reads storage, so the rules can be tested and previewed on their own.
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
 * <li>At least {@value #FORM_MIN_FIELDS} numbered field labels in capitals ("1. PUBLICATION NUMBER",
 *     "2. VOL/PART"): LAYOUT, as a form, such as the deficiency report bound into the back of a
 *     manual. Its boxes hold field names and blanks to fill in, not data. Uncaptioned only.</li>
 * <li>Otherwise a real table: REAL_INCOMPLETE when a page has no rows, else REAL_COMPLETE.</li>
 * </ol>
 *
 * <p><b>Images.</b> An image block step 300 described as a non-decorative TABLE is read as a table
 * when its caption (as the structure placed it) is a "Table ..." label, or when it has no label and
 * the model found no callouts. A "Figure ..." caption keeps it a figure: the vision model calls
 * drawings with a legend, flowcharts of text boxes, and screens showing a grid TABLE, and the label
 * is the document's own word, as in rules 2 and 3. Callouts mark a drawing for the same reason.
 * Only images read as tables are left out of the drawings rule 6 looks for.
 *
 * <p>An image whose Table label repeats that of a real table ending at most
 * {@value #CONTINUATION_MAX_PAGE_GAP} pages before it is a page of that table MinerU rendered as an
 * image ("Table 2-38 ... - Continued"), whatever kind step 300 gave it. It joins the table as a part
 * without rows, which makes the table REAL_INCOMPLETE, so re-extraction fills the page and the
 * table is described whole. Any other image read as a table is IMAGE_TABLE.
 *
 * <p><b>Figures.</b> A DRAWING table is linked to the largest drawing on its page. When there is
 * none and the table has a Figure label, it is linked to the image with the same label and sheet
 * nearest to it, at most {@value #MAX_FIGURE_LINK_PAGES} pages away.
 *
 * <p><b>Authored files.</b> Every table of a list step 210 wrote (Markdown, CSV, spreadsheet) is a
 * real table: REAL_COMPLETE, or LAYOUT when it has no cells. The rules above guess what a grid on a
 * printed page is; an author who wrote a table made it one, and a small sheet listing drawings
 * (DRAWN, CHECKED, SCALE columns) is data, not a title block. Its first row is its header, which
 * step 320 passes on to {@link TableNormalizer}.
 *
 * <p><b>Pages.</b> A table's page list holds the printed labels of its parts. A document without
 * pages (an authored file) has none, so its tables have an empty list rather than "1".
 */
public final class TableClassifier {

    static final double LARGE_FIGURE_PAGE_FRACTION = 0.15;
    static final int TITLE_BLOCK_MIN_TERMS = 3;
    static final int TITLE_BLOCK_MAX_ROWS = 15;
    static final Pattern FOLDOUT_LABEL = Pattern.compile("^F[OP]-\\d+$");
    static final int FORM_MIN_FIELDS = 4;
    /** Pages a table may skip to an image continuation, as StructureBuilder allows between table parts. */
    static final int CONTINUATION_MAX_PAGE_GAP = 2;
    /** Pages between a DRAWING table and the figure it is linked to by label. */
    static final int MAX_FIGURE_LINK_PAGES = 3;
    /** "1. PUBLICATION NUMBER": a field number, then a label whose first words are in capitals. */
    private static final Pattern FORM_FIELD = Pattern.compile("^(\\d{1,2})\\.\\s*([A-Z][^a-z]{3,19})");

    /** Words of a drawing title block, each counted once however often it occurs. */
    private static final Map<String, Pattern> TITLE_BLOCK_TERMS = titleBlockTerms();

    static final String NO_IMAGE_HINTS = "Step 300 has not finished for this run, so tables that MinerU read as"
            + " images are not counted.";

    private TableClassifier() {
    }

    /**
     * @param images          step 300's result per image element index
     * @param imagesDescribed step 300 has finished for the run; without it, image tables cannot be found
     */
    public static TableClassification classify(ContentList list, StructuredDocument doc, Map<Integer, ImageHint> images,
                                               boolean imagesDescribed) {
        Map<Integer, String> breadcrumbs = breadcrumbs(doc);
        Map<Integer, Caption> figureCaptions = figureCaptions(doc);
        Map<Integer, PageFacts> pages = pageFacts(list, images, figureCaptions);
        List<TableCandidate> out = new ArrayList<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            for (Unit unit : path.section().units()) {
                if (unit instanceof Unit.Table t) {
                    out.add(table(t, doc, pages, breadcrumbs, list.authored()));
                }
            }
        }
        Map<String, List<LabelledFigure>> figuresByLabel = labelledFigures(list, images, figureCaptions);
        out.replaceAll(c -> linkedByLabel(c, figuresByLabel, doc));
        list.blocks()
                .filter(b -> b instanceof Block.Image || b instanceof Block.Chart)
                .forEach(b -> {
                    Caption caption = figureCaptions.getOrDefault(b.ref().elementIndex(), Caption.NONE);
                    ImageHint hint = images.get(b.ref().elementIndex());
                    String reason = tableImageReason(hint, caption);
                    // A Table-labelled page of a real table joins it whatever kind the model chose:
                    // the label and the table before it say what the page is.
                    boolean labelled = hint != null && hint.kind() != null && !hint.decorative()
                            && caption.kind() == Caption.Kind.TABLE;
                    if (reason == null && !labelled) {
                        return;
                    }
                    TableCandidate image = imageTable(b, caption,
                            reason != null ? reason : "MinerU image captioned as a table: " + caption.text(), doc, breadcrumbs);
                    if (!joinContinuedTable(out, image, caption) && reason != null) {
                        out.add(image);
                    }
                });
        out.sort(Comparator.comparingInt(TableCandidate::elementIndex));
        return TableClassification.of(out, imagesDescribed ? List.of() : List.of(NO_IMAGE_HINTS));
    }

    // ---------------------------------------------------------------- tables

    /** @param authored the table is from a list step 210 wrote; see the class comment */
    private static TableCandidate table(Unit.Table t, StructuredDocument doc, Map<Integer, PageFacts> pages,
                                        Map<Integer, String> breadcrumbs, boolean authored) {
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
        if (authored) {
            category = t.table().isEmpty() ? TableCategory.LAYOUT : TableCategory.REAL_COMPLETE;
            reasons.add(t.table().isEmpty() ? "Authored table without cells"
                    : "Authored table (Markdown or spreadsheet): a data table, header in its first row");
        } else if (signals.titleBlockTerms().size() >= TITLE_BLOCK_MIN_TERMS && t.table().rowCount() <= TITLE_BLOCK_MAX_ROWS) {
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
        } else if (formFields(t) >= FORM_MIN_FIELDS) {
            category = TableCategory.LAYOUT;
            reasons.add("Uncaptioned form with %d numbered fields".formatted(formFields(t)));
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
                parts.stream().map(Part::pageLabel).filter(l -> !l.isEmpty()).distinct().toList(), t.table().rowCount(),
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

    /** How many distinct field numbers label cells as a form does: "1. PUBLICATION NUMBER", "2. VOL/PART". */
    static int formFields(Unit.Table t) {
        return (int) t.table().rows().stream()
                .flatMap(List::stream)
                .map(c -> FORM_FIELD.matcher(c.strip()))
                .filter(Matcher::find)
                .map(m -> m.group(1))
                .distinct()
                .count();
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

    /**
     * Why an image is read as a table, or null when it is not: step 300 must have called it a
     * non-decorative TABLE, and its caption must be a Table label, or it must have no label and no
     * callouts. A Figure label keeps it a figure whatever the model said.
     */
    static @Nullable String tableImageReason(@Nullable ImageHint hint, Caption caption) {
        if (hint == null || !hint.isTable()) {
            return null;
        }
        return switch (caption.kind()) {
            case TABLE -> "MinerU image that step 300 described as a table, captioned as a table: " + caption.text();
            case FIGURE -> null;
            case null -> hint.callouts() == 0
                    ? "Uncaptioned MinerU image that step 300 described as a table, with no callouts"
                    : null;
        };
    }

    private static TableCandidate imageTable(Block b, Caption caption, String reason, StructuredDocument doc,
                                             Map<Integer, String> breadcrumbs) {
        ElementRef ref = b.ref();
        String imagePath = switch (b) {
            case Block.Image img -> img.imagePath();
            case Block.Chart c -> c.imagePath();
            default -> throw new IllegalArgumentException("Not an image block: " + b);
        };
        String label = doc.pageLabel(ref.pageIdx());
        Part part = new Part(ref.elementIndex(), ref.pageIdx(), label, ref.bbox(), imagePath, PartStatus.IMAGE_ONLY, null);
        return new TableCandidate(TableCategory.IMAGE_TABLE, TableCandidate.Source.IMAGE_BLOCK, ref.elementIndex(),
                caption.isEmpty() ? null : caption.text(), breadcrumbs.get(ref.elementIndex()),
                label.isEmpty() ? List.of() : List.of(label), 0, 0,
                List.of(part), Signals.NONE, List.of(reason), null);
    }

    /**
     * Adds an image read as a table to the real table it continues: the nearest real table before
     * it with the same Table label, ending at most {@value #CONTINUATION_MAX_PAGE_GAP} pages
     * earlier. The table becomes REAL_INCOMPLETE, because the image page has no rows yet.
     *
     * @return whether the image was joined to a table in {@code tables}
     */
    static boolean joinContinuedTable(List<TableCandidate> tables, TableCandidate image, Caption caption) {
        if (caption.kind() != Caption.Kind.TABLE) {
            return false;
        }
        Part page = image.parts().getFirst();
        int found = -1;
        for (int i = 0; i < tables.size(); i++) {
            TableCandidate t = tables.get(i);
            int gap = page.pageIdx() - t.parts().getLast().pageIdx();
            boolean real = t.category() == TableCategory.REAL_COMPLETE || t.category() == TableCategory.REAL_INCOMPLETE;
            if (real && t.source() == TableCandidate.Source.TABLE_BLOCK && gap >= 1 && gap <= CONTINUATION_MAX_PAGE_GAP
                    && caption.sameLabel(Caption.parse(t.caption()))
                    && (found < 0 || t.parts().getLast().pageIdx() > tables.get(found).parts().getLast().pageIdx())) {
                found = i;
            }
        }
        if (found < 0) {
            return false;
        }
        TableCandidate t = tables.get(found);
        List<Part> parts = new ArrayList<>(t.parts());
        parts.add(page);
        List<String> pages = new ArrayList<>(t.pages());
        if (!pages.contains(page.pageLabel())) {
            pages.add(page.pageLabel());
        }
        List<String> reasons = new ArrayList<>(t.reasons());
        reasons.add("Page " + page.pageLabel() + " is an image of this table (element " + page.elementIndex()
                + "), so it has no rows yet");
        tables.set(found, new TableCandidate(TableCategory.REAL_INCOMPLETE, t.source(), t.elementIndex(), t.caption(),
                t.sectionPath(), pages, t.rows(), t.columns(), parts, t.signals(), reasons, t.figure()));
        return true;
    }

    // ---------------------------------------------------------------- figure links

    /** A non-decorative image or chart with a Figure label, and the page it is on. */
    private record LabelledFigure(FigureRef ref, int pageIdx) {
    }

    /** Key of a figure sheet: label number and sheet, so sheet 2 of a figure never links to sheet 3. */
    private static String sheetKey(Caption c) {
        return c.number() + "#" + (c.sheet() == null ? "" : c.sheet());
    }

    /**
     * Images and charts with a Figure label by {@link #sheetKey}, leaving out decorative ones and
     * those read as tables.
     */
    private static Map<String, List<LabelledFigure>> labelledFigures(ContentList list, Map<Integer, ImageHint> images,
                                                                      Map<Integer, Caption> figureCaptions) {
        Map<String, List<LabelledFigure>> out = new HashMap<>();
        list.blocks().forEach(b -> {
            String path = switch (b) {
                case Block.Image img -> img.imagePath();
                case Block.Chart c -> c.imagePath();
                default -> null;
            };
            Caption caption = figureCaptions.get(b.ref().elementIndex());
            if (path == null || caption == null || caption.kind() != Caption.Kind.FIGURE || caption.number() == null) {
                return;
            }
            ImageHint hint = images.get(b.ref().elementIndex());
            if (hint != null && (hint.decorative() || tableImageReason(hint, caption) != null)) {
                return;
            }
            out.computeIfAbsent(sheetKey(caption), k -> new ArrayList<>())
                    .add(new LabelledFigure(new FigureRef(b.ref().elementIndex(), path, caption.text()), b.ref().pageIdx()));
        });
        return out;
    }

    /**
     * A DRAWING table with a Figure label and no drawing on its page, linked to the image with the
     * same label and sheet nearest to it, at most {@value #MAX_FIGURE_LINK_PAGES} pages away. A
     * figure's legend or parts list is often printed on the page after the drawing, or the drawing
     * on a foldout before it. The distance keeps a reused number, such as "Figure 1" in each
     * appendix, from linking across the document. Any other candidate is returned unchanged.
     */
    static TableCandidate linkedByLabel(TableCandidate c, Map<String, List<LabelledFigure>> labelled,
                                        StructuredDocument doc) {
        if (c.category() != TableCategory.DRAWING || c.figure() != null) {
            return c;
        }
        Caption caption = Caption.parse(c.caption());
        if (caption.kind() != Caption.Kind.FIGURE || caption.number() == null) {
            return c;
        }
        int page = c.parts().getFirst().pageIdx();
        LabelledFigure nearest = labelled.getOrDefault(sheetKey(caption), List.of()).stream()
                .filter(f -> Math.abs(f.pageIdx() - page) <= MAX_FIGURE_LINK_PAGES)
                .min(Comparator.comparingInt((LabelledFigure f) -> Math.abs(f.pageIdx() - page))
                        .thenComparingInt(f -> f.ref().elementIndex()))
                .orElse(null);
        if (nearest == null) {
            return c;
        }
        List<String> reasons = new ArrayList<>(c.reasons());
        reasons.add("Figure found by its label on page " + doc.pageLabel(nearest.pageIdx()) + " (element "
                + nearest.ref().elementIndex() + ")");
        return new TableCandidate(c.category(), c.source(), c.elementIndex(), c.caption(), c.sectionPath(), c.pages(),
                c.rows(), c.columns(), c.parts(), c.signals(), reasons, nearest.ref());
    }

    /**
     * The caption of every image and chart as the structure placed it: labels found per caption
     * line, lines MinerU put outside the block moved onto it, and foldout footer titles applied.
     * MinerU's own caption text often puts the label second ("LS1, FR 59 - 64" then "Figure 1-26
     * ..."), where a label at the start of the joined text is not found.
     */
    static Map<Integer, Caption> figureCaptions(StructuredDocument doc) {
        Map<Integer, Caption> out = new HashMap<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            for (Unit unit : path.section().units()) {
                if (unit instanceof Unit.Figure f && !f.caption().isEmpty()) {
                    out.put(f.ref().elementIndex(), f.caption());
                }
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- page facts

    /**
     * What a page holds besides its tables.
     *
     * @param largeFigure  the largest non-decorative image or chart covering enough of the page, if any
     * @param footerFigure the figure title printed in the page footer, if any
     */
    private record PageFacts(@Nullable Block largeFigure, @Nullable String footerFigure,
                             @Nullable Caption largeFigureCaption) {

        static final PageFacts EMPTY = new PageFacts(null, null, null);

        @Nullable FigureRef figureRef() {
            if (largeFigure == null) {
                return null;
            }
            String path = largeFigure instanceof Block.Image img ? img.imagePath()
                    : largeFigure instanceof Block.Chart c ? c.imagePath() : null;
            String caption = largeFigureCaption != null ? largeFigureCaption.text() : footerFigure;
            return new FigureRef(largeFigure.ref().elementIndex(), path, caption);
        }
    }

    private static Map<Integer, PageFacts> pageFacts(ContentList list, Map<Integer, ImageHint> images,
                                                     Map<Integer, Caption> figureCaptions) {
        Map<Integer, PageFacts> out = new HashMap<>();
        for (ContentList.Page page : list.pages()) {
            Block largest = null;
            String footer = null;
            for (Block b : page.blocks()) {
                switch (b) {
                    case Block.Image img when drawing(img, images, figureCaptions) -> largest = larger(largest, img);
                    case Block.Chart c when drawing(c, images, figureCaptions) -> largest = larger(largest, c);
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
                Caption caption = largest == null ? null : figureCaptions.get(largest.ref().elementIndex());
                out.put(page.pageIdx(), new PageFacts(largest, footer, caption));
            }
        }
        return out;
    }

    /** An image or chart large enough to be a drawing, unless step 300 called it decorative or it is read as a table. */
    private static boolean drawing(Block b, Map<Integer, ImageHint> images, Map<Integer, Caption> figureCaptions) {
        ImageHint hint = images.get(b.ref().elementIndex());
        if (hint != null && (hint.decorative()
                || tableImageReason(hint, figureCaptions.getOrDefault(b.ref().elementIndex(), Caption.NONE)) != null)) {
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
