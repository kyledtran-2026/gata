package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.common.util.StringCleaner;
import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns a content list into a {@link StructuredDocument}.
 *
 * <p>Text rules come from {@link DocumentConventions}; this class applies the rules that hold for
 * every document, all learned from MinerU's output:
 *
 * <ul>
 * <li>Page headers, footers, page numbers, and margin text are dropped from the body, after the
 *     page labels and figure titles printed in footers have been read from them. Page footnotes
 *     are kept as body text, because MinerU also files procedure steps at the bottom of a page there.</li>
 * <li>An admonition label ("DANGER" as a title block) takes the paragraph after it as its text,
 *     and further paragraphs with the same indent when that indent differs from the body text's.</li>
 * <li>A paragraph that does not end a sentence, followed by one that starts in lower case, is one
 *     paragraph split by a page or column break and is joined.</li>
 * <li>A table without HTML right after a table is a continuation page. MinerU leaves it empty both
 *     when it moved the rows into the first page's HTML and when it failed; the two are told apart
 *     by whether the first part holds more rows than its box can show.</li>
 * <li>A table with HTML continues the previous one when its caption says so or repeats the label
 *     (for a figure, the label and sheet), or when it has no caption, starts at the top of the next
 *     page, and has the same columns. An uncaptioned first part takes the name its continuation
 *     page gives it.</li>
 * <li>Captions MinerU put in the wrong place are moved to their block: a figure caption inside a
 *     table's caption goes to the uncaptioned figure or table above it; a caption line (title or
 *     paragraph) goes to the table or figure after it on the page, joined with that block's own
 *     caption when the block's has no label, or to the uncaptioned one printed right below it
 *     when MinerU read the line before other blocks; a figure caption line after an uncaptioned
 *     table names that table; a second table label inside a table's caption belongs to the next
 *     table on the page, which passes its own label on to the one after it.</li>
 * <li>A title right after a bare "CHAPTER 6" or "SECTION II" label completes that heading.</li>
 * <li>A chapter or appendix whose heading MinerU missed is opened where the page labels change
 *     prefix ("J-40" to "K-1"), if the new prefix recurs on the next pages and comes later in order.</li>
 * <li>Spaces a PDF's text layer put inside words ("e ng i n e") are removed when the caller passes a
 *     word test ({@link LetterSpacingRepair}), in documents that have line breaks.</li>
 * <li>Words a PDF line break split with a hyphen ("STA-TOR") are rejoined when the document spells
 *     them whole elsewhere, when the word test knows the joined word and not both parts, or when
 *     the project decided so ({@link TextRepair}), in documents that
 *     have line breaks: MinerU's reading of a PDF or image, never an authored file or MinerU's
 *     native reading of Word, HTML, or slides.</li>
 * </ul>
 *
 * <p><b>Authored files.</b> A content list step 210 wrote from a Markdown, text, CSV, or spreadsheet
 * file ({@link ContentList#authored()}) carries its author's structure, so three rules differ:
 *
 * <ul>
 * <li>When it has title blocks, they are the author's headings: a title's level is its section
 *     depth ({@code ##} nests under {@code #}). The conventions still say what kind of heading it
 *     is (numbered, chapter, an admonition label), but a title they would drop or call body text
 *     still opens a section, because the author wrote it as a heading. Paragraphs never open a
 *     section then, even one that looks numbered: the author chose not to make it a heading.</li>
 * <li>Without title blocks (plain text), paragraphs are classified as MinerU's are, so numbered
 *     headings ("6-4.3 Removal") open sections there.</li>
 * <li>Paragraphs are never joined: a blank line between two paragraphs is the author's, not a
 *     page or column break.</li>
 * </ul>
 *
 * <p>The document has no pages (its blocks are all on page 0) and no boxes, so the layout rules
 * above leave it alone.
 */
public final class StructureBuilder {

    /** Smallest plausible row height on MinerU's 0..1000 page scale (one line of small print). */
    static final int MIN_ROW_HEIGHT = 12;
    /** Pages a table may skip to its continuation, such as the blank back of a foldout. */
    static final int MAX_TABLE_PAGE_GAP = 2;
    /** A captionless table starting above this y on its page can be the previous table's next page. */
    static final int TABLE_TOP_OF_PAGE = 200;
    /** A caption line ends at most this far above the block it names (0..1000 page scale). */
    static final int MAX_CAPTION_GAP = 30;
    /** Admonition paragraphs line up within this many units. */
    static final int INDENT_TOLERANCE = 8;
    /** An admonition's text counts as indented when it starts this much right of the body text. */
    static final int MIN_INDENT = 20;
    static final int MAX_ADMONITION_PARAGRAPHS = 4;
    /** Longest title an out-of-sequence numbered heading may have and still be kept as a heading. */
    static final int MAX_OUT_OF_SEQUENCE_TITLE = 120;
    /** Uncaptioned images smaller than this share of the page are icons until step 300 says otherwise. */
    static final double DECORATIVE_MAX_PAGE_FRACTION = 0.004;
    /**
     * A new page-label prefix counts when at least {@code LABEL_MIN_SAME} of the {@code LABEL_WINDOW}
     * labeled pages starting with it share it, so one misread label does not open an appendix and
     * one interleaved vendor page does not cancel a real one.
     */
    static final int LABEL_WINDOW = 4;
    static final int LABEL_MIN_SAME = 2;
    /** Share of pages the most common header must appear on to be taken as the document id. */
    static final double DOCUMENT_ID_MIN_SHARE = 0.3;

    private static final Pattern NAVIGATION_TITLE = Pattern.compile(
            "(?i)^(table of contents|contents|list of (illustrations|figures|tables)|index)$");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?:;)\"”']$");

    private StructureBuilder() {
    }

    /**
     * Builds the structure with the given conventions. Which conventions a document gets (its run's
     * profile, its project's, or the best-scoring one) is decided by the caller. Split words are
     * decided by the document's vocabulary alone.
     */
    public static StructuredDocument build(ContentList list, DocumentConventions conventions) {
        return build(list, conventions, Map.of());
    }

    /**
     * @param splitWordDecisions the project's JOIN or KEEP per hyphenated form key ("hydrau-lic"),
     *                           applied ahead of the vocabulary rules; step 400 passes them
     */
    public static StructuredDocument build(ContentList list, DocumentConventions conventions,
                                           Map<String, SplitWord.Decision> splitWordDecisions) {
        return build(list, conventions, TextRepairInputs.of(splitWordDecisions));
    }

    /**
     * @param inputs the project's split-word decisions, and the word test for the letter-spacing
     *               repair; step 400 passes them ({@code TextRepairInputSource})
     */
    public static StructuredDocument build(ContentList list, DocumentConventions conventions, TextRepairInputs inputs) {
        return build(list, conventions, inputs, LanguageFilter.NONE);
    }

    /** @param language leaves out what is not in the run's language; steps 310, 320 and 400 pass it */
    public static StructuredDocument build(ContentList list, DocumentConventions conventions, TextRepairInputs inputs,
                                           LanguageFilter language) {
        return new Run(list, conventions, PageLabels.extract(list), inputs, language).build();
    }

    /**
     * Whether the document's pages are worth naming in chunks and table rows.
     *
     * <ul>
     * <li>Step 210 (Markdown, text, CSV, spreadsheets) puts the whole file on page 0: no pages.</li>
     * <li>Step 200 on a PDF or an image: real pages, and every block has a box.</li>
     * <li>Step 200 on a deck: one page per slide, so "Page 3" is slide 3.</li>
     * <li>Step 200 on a Word, OpenDocument text, RTF, EPUB, or HTML file: MinerU reads it natively and
     *     puts it all on one page without boxes, so "Page 1" on every chunk would say nothing.</li>
     * </ul>
     * The rule is read from the list itself, so no step needs the file type: more than one page,
     * or any block with a box.
     */
    static boolean paginated(ContentList list) {
        return !list.authored()
                && (list.pages().size() > 1 || list.blocks().anyMatch(b -> !b.ref().bbox().equals(BBox.NONE)));
    }

    // ---------------------------------------------------------------- build state

    private static final class SectionAcc {
        SectionKind kind;
        final @Nullable String number;
        String title;
        final int depth;
        boolean synthetic;
        final List<Unit> units = new ArrayList<>();
        final List<SectionAcc> children = new ArrayList<>();

        SectionAcc(SectionKind kind, @Nullable String number, String title, int depth, boolean synthetic) {
            this.kind = kind;
            this.number = number;
            this.title = title;
            this.depth = depth;
            this.synthetic = synthetic;
        }

        /** A chapter, appendix, or section heading that so far is only its label, such as "CHAPTER 6". */
        boolean bareLabel() {
            return (kind == SectionKind.CHAPTER || kind == SectionKind.APPENDIX || kind == SectionKind.SECTION)
                    && number != null && title.toUpperCase().matches("(CHAPTER|APPENDIX|SECTION) " + Pattern.quote(number.toUpperCase()));
        }

        Section freeze() {
            return new Section(kind, number, title, depth, synthetic, units,
                    children.stream().map(SectionAcc::freeze).toList());
        }
    }

    private static final class Run {
        private final ContentList list;
        private final DocumentConventions conventions;
        /** Title blocks are the author's headings: an authored list that has any. */
        private final boolean authoredHeadings;
        private final Map<Integer, String> pageLabels;
        private final Map<Integer, String> chapterStarts;
        private final Map<Integer, Caption> footerCaptions = new HashMap<>();
        private final Set<Integer> footerCaptionUsed = new HashSet<>();
        private final List<Diagnostic> diagnostics = new ArrayList<>();
        private final List<SectionAcc> stack = new ArrayList<>();
        private final List<Block> body = new ArrayList<>();
        private final Map<Integer, Integer> leftMargins = new HashMap<>();
        private @Nullable String currentPrefix;
        private @Nullable Caption pendingCaption;
        /** Caption lines taken for a block further on, by that block's index in {@link #body}. */
        private final Map<Integer, Caption> captionsBelow = new HashMap<>();
        /** Table labels found in an earlier table's caption, for the next tables on {@link #forwardedPage}. */
        private final List<Caption> forwarded = new ArrayList<>();
        private int forwardedPage = -1;
        /** Index in {@link #body} of the block being processed. */
        private int current;
        private int lastProseX0 = -1;
        private int lastPage = -1;
        private final TextRepairInputs inputs;
        private final LanguageFilter language;

        Run(ContentList list, DocumentConventions conventions, Map<Integer, String> pageLabels,
            TextRepairInputs inputs, LanguageFilter language) {
            this.list = list;
            this.conventions = conventions;
            this.inputs = inputs;
            this.language = language;
            this.authoredHeadings = list.authored() && list.blocks().anyMatch(Block.Title.class::isInstance);
            this.pageLabels = pageLabels;
            this.chapterStarts = chapterStarts(pageLabels, conventions);
            stack.add(new SectionAcc(SectionKind.ROOT, null, "", 0, false));
        }

        StructuredDocument build() {
            for (Block b : list.blocks().toList()) {
                if (b instanceof Block.PageFurniture f && f.kind() != Block.FurnitureKind.FOOTNOTE) {
                    if (f.kind() == Block.FurnitureKind.FOOTER) {
                        Caption c = Caption.parse(f.text().plain());
                        if (c.kind() == Caption.Kind.FIGURE) {
                            footerCaptions.putIfAbsent(f.ref().pageIdx(), c);
                        }
                    }
                    continue;
                }
                if (b instanceof Block.Paragraph) {
                    leftMargins.merge(b.ref().pageIdx(), b.ref().bbox().x0(), Math::min);
                }
                body.add(b);
            }
            for (int i = 0; i < body.size(); i++) {
                i = process(i);
            }
            LanguageFilter.Result filtered = language.apply(stack.getFirst().freeze());
            Section root = filtered.root();
            List<SplitWord> splitWords = List.of();
            List<SpacedClause> spacedClauses = List.of();
            LetterSpacingRepair.Summary letterSpacing = LetterSpacingRepair.Summary.NONE;
            if (hasLineBreaks(list)) {
                if (inputs.wordTest() != null && language.project() == ProjectLanguage.ENGLISH) {
                    // Before the hyphen repair: "STA- TOR" is a candidate only between whole words,
                    // which letter-spaced text does not have.
                    LetterSpacingRepair.Result spaced = LetterSpacingRepair.repair(root, inputs.wordTest(),
                            inputs.letterSpacing(), inputs.spacingDecisions());
                    root = spaced.root();
                    spacedClauses = spaced.clauses();
                    letterSpacing = spaced.summary();
                }
                // After the whole tree exists: a form is decided from the vocabulary of the whole document.
                TextRepair.Result repaired = TextRepair.repair(root, inputs.splitWordDecisions(), inputs.wordTest());
                root = repaired.root();
                splitWords = repaired.splitWords();
            }
            reportIncompleteTables(root);
            return new StructuredDocument(documentTitle(), documentId(), conventions.name(), root, pageLabels, diagnostics,
                    paginated(list), splitWords, spacedClauses, letterSpacing, filtered.summary());
        }

        /**
         * Whether the text was laid out in lines that a hyphen could have broken: MinerU's reading of
         * a PDF or an image, where every block has a box. MinerU reads Word, HTML, and slide files
         * natively without boxes and without line breaks, and an authored file's lines are its
         * author's, so their hyphens are all real.
         */
        static boolean hasLineBreaks(ContentList list) {
            return !list.authored() && list.blocks().anyMatch(b -> !b.ref().bbox().equals(BBox.NONE));
        }

        /** Handles body block {@code i}; returns the index of the last block consumed. */
        private int process(int i) {
            Block block = body.get(i);
            current = i;
            enterPage(block.ref());
            switch (block) {
                case Block.Title t -> {
                    if (captionLine(clean(t.text().plain()), t.ref(), i)) {
                        return i;
                    }
                    if (authoredHeadings) {
                        return authoredTitle(t, i);
                    }
                    return handleRole(conventions.classifyTitle(clean(t.text().plain())), t.text(), t.ref(), i);
                }
                case Block.Paragraph p -> {
                    if (captionLine(clean(p.text().plain()), p.ref(), i)) {
                        return i;
                    }
                    LineRole role = conventions.classifyParagraph(clean(p.text().plain()));
                    if (authoredHeadings && role instanceof LineRole.Heading) {
                        // "6-4.3 Removal" written as a paragraph: the author chose not to make it a heading.
                        prose(clean(p.text().markdown()), p.ref());
                        return i;
                    }
                    return handleRole(role, p.text(), p.ref(), i);
                }
                case Block.PageFurniture f -> { // only footnotes reach here
                    return handleRole(conventions.classifyParagraph(clean(f.text().plain())), f.text(), f.ref(), i);
                }
                case Block.ListBlock l -> {
                    List<String> items = l.items().stream().map(it -> clean(it.markdown())).filter(s -> !s.isEmpty()).toList();
                    if (!items.isEmpty()) {
                        add(new Unit.ListUnit(items, l.kind() == Block.ListKind.REFERENCE, l.ref()));
                    }
                }
                case Block.IndexBlock x -> {
                    List<String> entries = x.entries().stream().map(e -> clean(e.plain())).filter(s -> !s.isEmpty()).toList();
                    if (!entries.isEmpty()) {
                        add(new Unit.Navigation(entries, x.ref()));
                    }
                }
                case Block.Table t -> table(t);
                case Block.Image img -> figure(Unit.FigureKind.IMAGE, img.imagePath(), img.caption(), img.footnote(), "", img.ref());
                case Block.Chart c -> figure(Unit.FigureKind.CHART, c.imagePath(), c.caption(), c.footnote(), clean(c.content()), c.ref());
                case Block.Seal s -> figure(Unit.FigureKind.SEAL, s.imagePath(), RichText.EMPTY, RichText.EMPTY, clean(s.text().plain()), s.ref());
                case Block.Equation e -> {
                    if (!e.math().isBlank()) {
                        add(new Unit.Equation(e.math().strip(), e.imagePath(), e.ref()));
                    }
                }
                case Block.Code c -> {
                    String text = c.body().plain().strip();
                    if (!text.isEmpty()) {
                        add(new Unit.Code(c.language(), clean(c.caption().plain()), text, c.ref()));
                    }
                }
                case Block.Unknown u -> {
                    diagnostics.add(new Diagnostic(Diagnostic.Code.UNKNOWN_BLOCK, "Unknown MinerU block type " + u.type(), u.ref()));
                    prose(clean(u.text().markdown()), u.ref());
                }
            }
            return i;
        }

        private int handleRole(LineRole role, RichText text, ElementRef ref, int i) {
            switch (role) {
                case LineRole.Heading h -> {
                    if (openHeading(h, ref)) {
                        prose(h.runIn(), ref);
                    } else {
                        prose(clean(text.markdown()), ref);
                    }
                }
                case LineRole.Admonition a -> {
                    return admonition(a, ref, i);
                }
                case LineRole.Continuation c -> {
                    // Only meaningful at the start of a volume, where nothing is open yet:
                    // "SECTION II REPAIR (CON'T)" then opens section II.
                    if (stack.size() == 1 && !c.baseTitle().isEmpty()
                            && conventions.classifyTitle(c.baseTitle()) instanceof LineRole.Heading h) {
                        openHeading(h, ref);
                    }
                }
                case LineRole.CaptionLine c -> {
                    if (i + 1 < body.size() && unlabelledCaption(body.get(i + 1))) {
                        pendingCaption = c.caption();
                    } else {
                        prose(c.caption().text(), ref);
                    }
                }
                case LineRole.Noise n -> {
                    // dropped
                }
                case LineRole.Body b -> prose(clean(text.markdown()), ref);
            }
            return i;
        }

        /**
         * An author's heading (see the class comment). The conventions say what it is; its level
         * says how deep it goes. The page-label and numbering-sequence rules of
         * {@link #openHeading} are left out: an authored file has no page labels, and its author
         * placed each heading where it belongs.
         */
        private int authoredTitle(Block.Title t, int i) {
            String text = clean(t.text().plain());
            if (text.isEmpty()) {
                return i;
            }
            int depth = Math.max(1, t.level());
            switch (conventions.classifyTitle(text)) {
                case LineRole.Admonition a -> {
                    return admonition(a, t.ref(), i);
                }
                case LineRole.Heading h -> {
                    SectionKind kind = h.kind() == SectionKind.TITLED && NAVIGATION_TITLE.matcher(h.title()).matches()
                            ? SectionKind.NAVIGATION : h.kind();
                    open(kind == SectionKind.ROOT ? SectionKind.TITLED : kind, h.number(), h.title(), depth, false);
                    prose(h.runIn(), t.ref());
                }
                // Body, noise, a running head: whatever the conventions would make of a PDF title,
                // the author wrote this one as a heading.
                default -> open(NAVIGATION_TITLE.matcher(text).matches() ? SectionKind.NAVIGATION : SectionKind.TITLED,
                        null, text, depth, false);
            }
            return i;
        }

        // ------------------------------------------------------------ sections

        /** Opens the section for a heading; false when the heading was rejected and its text is body text. */
        private boolean openHeading(LineRole.Heading h, ElementRef ref) {
            switch (h.kind()) {
                case CHAPTER, APPENDIX -> {
                    SectionAcc open = openChapter();
                    if (open != null && open.synthetic && Objects.equals(open.number, h.number())) {
                        open.title = h.title(); // the heading MinerU found, for the chapter opened from page labels
                        open.synthetic = false;
                    } else {
                        open(h.kind(), h.number(), h.title(), 1, false);
                    }
                    currentPrefix = h.number();
                }
                case SECTION -> open(SectionKind.SECTION, h.number(), h.title(), 2, false);
                case NUMBERED -> {
                    String number = Objects.requireNonNull(h.number());
                    int dash = number.indexOf('-');
                    if (dash > 0) {
                        String prefix = number.substring(0, dash);
                        if (!conventions.acceptsNumberPrefix(currentPrefix, prefix)) {
                            return outOfSequence(h, ref);
                        }
                        if (!prefix.equals(currentPrefix) && conventions.chapterKeyOfPageLabel(prefix + "-1") != null
                                && !prefix.equals(openChapterNumber())) {
                            openFromLabel(prefix, ref);
                        }
                        currentPrefix = prefix;
                    }
                    open(SectionKind.NUMBERED, number, h.title(), h.depth(), false);
                }
                case TITLED, NAVIGATION -> {
                    SectionAcc top = stack.getLast();
                    if (top.bareLabel() && top.units.isEmpty() && top.children.isEmpty()) {
                        top.title = top.title + " " + h.title(); // "CHAPTER 6" then "CORRECTIVE MAINTENANCE"
                        return true;
                    }
                    SectionKind kind = NAVIGATION_TITLE.matcher(h.title()).matches() ? SectionKind.NAVIGATION : SectionKind.TITLED;
                    open(kind, null, h.title(), anchorDepth() + 1, false);
                }
                case ROOT -> throw new IllegalArgumentException("A heading cannot open the root");
            }
            return true;
        }

        /**
         * A numbered heading that does not fit the open chapter, such as "5-1" of a bound-in vendor
         * manual inside appendix D. With a short title split off by a period it is kept as an
         * unnumbered heading (number in the title) below the open appendix; otherwise its text is
         * body text, because a real heading would have had a title.
         */
        private boolean outOfSequence(LineRole.Heading h, ElementRef ref) {
            boolean keep = !h.title().isEmpty() && h.title().length() <= MAX_OUT_OF_SEQUENCE_TITLE;
            diagnostics.add(new Diagnostic(Diagnostic.Code.NUMBERING_OUT_OF_SEQUENCE, "\"" + h.number() + "\" in "
                    + currentPrefix + (keep ? ": kept as unnumbered heading" : ": kept as body text"), ref));
            if (keep) {
                open(SectionKind.TITLED, null, h.number() + " " + h.title(), anchorDepth() + 1, false);
            }
            return keep;
        }

        private void open(SectionKind kind, @Nullable String number, String title, int depth, boolean synthetic) {
            while (stack.size() > 1 && stack.getLast().depth >= depth) {
                stack.removeLast();
            }
            SectionAcc s = new SectionAcc(kind, number, title, depth, synthetic);
            stack.getLast().children.add(s);
            stack.add(s);
            lastProseX0 = -1;
        }

        /** Depth of the innermost numbered section, chapter, appendix, or section; 0 when none is open. */
        private int anchorDepth() {
            for (int k = stack.size() - 1; k > 0; k--) {
                if (stack.get(k).kind.structural()) {
                    return stack.get(k).depth;
                }
            }
            return 0;
        }

        private @Nullable SectionAcc openChapter() {
            return stack.size() > 1 && stack.get(1).depth == 1
                    && (stack.get(1).kind == SectionKind.CHAPTER || stack.get(1).kind == SectionKind.APPENDIX)
                    ? stack.get(1) : null;
        }

        private @Nullable String openChapterNumber() {
            SectionAcc c = openChapter();
            return c == null ? null : c.number;
        }

        private void enterPage(ElementRef ref) {
            int page = ref.pageIdx();
            if (page == lastPage) {
                return;
            }
            String key = null;
            for (int p = lastPage + 1; p <= page; p++) {
                key = chapterStarts.getOrDefault(p, key);
            }
            lastPage = page;
            if (key != null && !key.equals(openChapterNumber())) {
                openFromLabel(key, ref);
            }
        }

        private void openFromLabel(String key, ElementRef ref) {
            LineRole.Heading h = conventions.chapterHeading(key);
            open(h.kind(), key, h.title(), 1, true);
            currentPrefix = key;
            diagnostics.add(new Diagnostic(Diagnostic.Code.SECTION_FROM_PAGE_LABEL,
                    "Opened " + h.title() + " from page label " + pageLabels.get(ref.pageIdx()), ref));
        }

        /**
         * Pages where page labels show a new chapter or appendix. A change counts only if the new
         * prefix recurs on the following labeled pages and comes later than the current one, so a
         * bound-in vendor manual that prints "A-12" inside appendix G does not reopen appendix A.
         */
        private static Map<Integer, String> chapterStarts(Map<Integer, String> labels, DocumentConventions conventions) {
            List<Map.Entry<Integer, String>> keyed = new ArrayList<>();
            labels.forEach((page, label) -> {
                String key = conventions.chapterKeyOfPageLabel(label);
                if (key != null) {
                    keyed.add(Map.entry(page, key));
                }
            });
            Map<Integer, String> starts = new TreeMap<>();
            String current = null;
            for (int k = 0; k < keyed.size(); k++) {
                String key = keyed.get(k).getValue();
                if (key.equals(current)) {
                    continue;
                }
                int window = Math.min(LABEL_WINDOW, keyed.size() - k);
                int same = 0;
                for (int n = k; n < k + window; n++) {
                    same += keyed.get(n).getValue().equals(key) ? 1 : 0;
                }
                boolean persistent = same >= Math.min(LABEL_MIN_SAME, window);
                if (persistent && (current == null || comesAfter(key, current))) {
                    starts.put(keyed.get(k).getKey(), key);
                    current = key;
                }
            }
            return starts;
        }

        /** Chapters count up, appendices follow chapters and count up by letter. */
        private static boolean comesAfter(String key, String current) {
            boolean keyDigits = Character.isDigit(key.charAt(0));
            boolean currentDigits = Character.isDigit(current.charAt(0));
            if (keyDigits && currentDigits) {
                return Integer.parseInt(key) > Integer.parseInt(current);
            }
            if (keyDigits != currentDigits) {
                return !keyDigits;
            }
            return key.compareTo(current) > 0;
        }

        // ------------------------------------------------------------ units

        private void add(Unit unit) {
            stack.getLast().units.add(unit);
        }

        private @Nullable Unit lastUnit() {
            List<Unit> units = stack.getLast().units;
            return units.isEmpty() ? null : units.getLast();
        }

        private void prose(String text, ElementRef ref) {
            if (text == null || text.isBlank()) {
                return;
            }
            // An authored paragraph is never a page- or column-break fragment of the one before it.
            if (!list.authored() && lastUnit() instanceof Unit.Prose last && continues(last.text(), text)) {
                List<ElementRef> refs = new ArrayList<>(last.refs());
                refs.add(ref);
                String joined = last.text().endsWith("-") ? last.text() + text : last.text() + " " + text;
                List<Unit> units = stack.getLast().units;
                units.set(units.size() - 1, new Unit.Prose(joined, refs));
            } else {
                add(new Unit.Prose(text, List.of(ref)));
            }
            lastProseX0 = ref.bbox().x0();
        }

        private static boolean continues(String previous, String next) {
            return !SENTENCE_END.matcher(previous).find() && Character.isLowerCase(next.codePointAt(0));
        }

        private int admonition(LineRole.Admonition a, ElementRef labelRef, int i) {
            if (!a.inlineText().isEmpty()) {
                add(new Unit.Admonition(a.kind(), a.inlineText(), List.of(labelRef)));
                return i;
            }
            List<ElementRef> refs = new ArrayList<>(List.of(labelRef));
            List<String> texts = new ArrayList<>();
            int bodyX0 = -1;
            boolean indented = false;
            int j = i + 1;
            while (j < body.size() && texts.size() < MAX_ADMONITION_PARAGRAPHS) {
                Block next = body.get(j);
                int x0 = next.ref().bbox().x0();
                boolean indentedHere = indented(next.ref());
                String markdown = switch (next) {
                    case Block.Paragraph p -> bodyText(p.text(), conventions.classifyParagraph(clean(p.text().plain())));
                    case Block.PageFurniture f -> bodyText(f.text(), conventions.classifyParagraph(clean(f.text().plain())));
                    case Block.ListBlock l -> l.items().stream().map(it -> clean(it.markdown()))
                            .filter(x -> !x.isEmpty()).collect(Collectors.joining("\n"));
                    // MinerU sometimes calls a one-line note ("Hatch is open/secured.") a title; only an
                    // indented one is taken, so a real heading after an empty label is not swallowed.
                    case Block.Title t when texts.isEmpty() && indentedHere
                            && conventions.classifyTitle(clean(t.text().plain())) instanceof LineRole.Heading h
                            && h.kind() == SectionKind.TITLED -> clean(t.text().markdown());
                    default -> null;
                };
                if (markdown == null || markdown.isEmpty() || next.ref().pageIdx() > labelRef.pageIdx() + 1) {
                    break;
                }
                if (texts.isEmpty()) {
                    bodyX0 = x0;
                    indented = indentedHere;
                } else if (!indented || Math.abs(x0 - bodyX0) > INDENT_TOLERANCE || TextRules.isStep(markdown)) {
                    break;
                }
                enterPage(next.ref());
                texts.add(markdown);
                refs.add(next.ref());
                j++;
            }
            add(new Unit.Admonition(a.kind(), String.join("\n\n", texts), refs));
            return j - 1;
        }

        /**
         * Whether a block starts right of the page's body text. The margin is measured per page,
         * because facing pages have different margins (x0 52 on even pages, 111 on odd ones in the
         * AWE manuals); a page without paragraphs falls back to the last paragraph seen.
         */
        private boolean indented(ElementRef ref) {
            int margin = leftMargins.getOrDefault(ref.pageIdx(), lastProseX0);
            return margin >= 0 && ref.bbox().x0() >= margin + MIN_INDENT;
        }

        /** The block's text if it is plain body text, else null (a heading or another label ends the admonition). */
        private @Nullable String bodyText(RichText text, LineRole role) {
            return role instanceof LineRole.Body ? clean(text.markdown()) : null;
        }

        private void figure(Unit.FigureKind kind, @Nullable String imagePath, RichText captionText, RichText footnote,
                            String text, ElementRef ref) {
            // Labels per caption line, as for tables: MinerU often puts the label second
            // ("LS1, FR 59 - 64" then "Figure 1-26 ..."), and the joined text has no label at its start.
            SplitCaption split = captionOf(captionText);
            Caption own = split.caption();
            for (Caption stray : split.strays()) {
                if (!giveToPrevious(stray, ref.pageIdx())) {
                    own = Caption.parse(own.text() + " " + stray.text());
                }
            }
            for (Caption extra : split.forward()) {
                own = Caption.parse(own.text() + " " + extra.text());
            }
            Caption caption = takeCaption(own);
            if (caption.isEmpty() && kind != Unit.FigureKind.SEAL && footerCaptions.containsKey(ref.pageIdx())
                    && footerCaptionUsed.add(ref.pageIdx())) {
                caption = footerCaptions.get(ref.pageIdx()); // foldouts print the figure title in the footer
            }
            String foot = clean(footnote.plain());
            boolean decorative = kind == Unit.FigureKind.IMAGE && caption.isEmpty() && foot.isEmpty()
                    && ref.bbox().pageFraction() < DECORATIVE_MAX_PAGE_FRACTION;
            add(new Unit.Figure(kind, caption, foot, imagePath, text, decorative, ref));
        }

        /**
         * The caption of the block being processed: its own, or the caption line just before it. When
         * the block's own caption has no label, the line before is its first line that MinerU split
         * off ("Table 1-67 List of ... Other" as a title, "Drawings - Lower Stage 3 - Continued" as the
         * table caption), so the two are joined.
         */
        private Caption takeCaption(Caption own) {
            Caption pending = pendingCaption != null ? pendingCaption : captionsBelow.remove(current);
            pendingCaption = null;
            if (pending == null || own.kind() != null) {
                return own;
            }
            return own.isEmpty() ? pending : Caption.parse(pending.text() + " " + own.text());
        }

        // ------------------------------------------------------------ caption lines

        /**
         * Takes a title or paragraph that is a labelled caption as the caption of the block it belongs
         * to, instead of text. MinerU leaves such lines outside the block in three ways:
         *
         * <ul>
         * <li>Before a table or figure on the same page that has no labelled caption of its own: the line is that
         *     block's caption, or the first half of it. This is also how a continuation page names
         *     its table ("Table 1-69 ... - Continued" as a paragraph above an uncaptioned table), so
         *     it is checked before the conventions, which treat "... Continued" titles as running
         *     heads.</li>
         * <li>Above an uncaptioned table or figure further on the same page, ending at most
         *     {@value #MAX_CAPTION_GAP} units above it: MinerU read the line before the blocks
         *     between them ("Table 7-138 ..." read before the end of Table 7-137 above it).</li>
         * <li>A figure caption after an uncaptioned table on the same page, when no captionless
         *     figure follows to claim it: the table is the drawing, read as a grid (figure captions
         *     sit below the figure).</li>
         * </ul>
         *
         * Lines longer than a title, or a figure line that ends a sentence ("Figure 2-86 shows the
         * door."), are text that cites a label, not a caption.
         *
         * @return whether the line was taken as a caption
         */
        private boolean captionLine(String text, ElementRef ref, int i) {
            if (text.length() > TextRules.MAX_TITLE_LENGTH) {
                return false;
            }
            Caption caption = Caption.parse(text);
            if (caption.kind() == null) {
                return false;
            }
            Block next = i + 1 < body.size() ? body.get(i + 1) : null;
            if (next != null && next.ref().pageIdx() == ref.pageIdx() && unlabelledCaption(next)) {
                pendingCaption = caption;
                return true;
            }
            int below = blockBelow(ref, i);
            if (below >= 0) {
                captionsBelow.put(below, caption);
                return true;
            }
            if (caption.kind() == Caption.Kind.FIGURE && !text.endsWith(".")
                    && lastUnit() instanceof Unit.Table t && t.caption().isEmpty() && t.lastPage() == ref.pageIdx()) {
                replaceLast(new Unit.Table(caption, t.footnote(), t.table(), t.parts()));
                return true;
            }
            return false;
        }

        /**
         * The uncaptioned table, image, or chart that starts right below a caption line later on the
         * same page: overlapping it across, and starting at most {@value #MAX_CAPTION_GAP} below
         * its bottom. -1 when there is none.
         */
        private int blockBelow(ElementRef line, int i) {
            for (int j = i + 1; j < body.size() && body.get(j).ref().pageIdx() == line.pageIdx(); j++) {
                Block b = body.get(j);
                BBox box = b.ref().bbox();
                int gap = box.y0() - line.bbox().y1();
                boolean across = box.x0() < line.bbox().x1() && line.bbox().x0() < box.x1();
                if (gap >= 0 && gap <= MAX_CAPTION_GAP && across && !captionsBelow.containsKey(j)) {
                    return unlabelledCaption(b) ? j : -1;
                }
            }
            return -1;
        }

        /** Whether a table follows block {@code i} on its page. */
        private boolean tableFollowsOnPage(int i) {
            int page = body.get(i).ref().pageIdx();
            for (int j = i + 1; j < body.size() && body.get(j).ref().pageIdx() == page; j++) {
                if (body.get(j) instanceof Block.Table) {
                    return true;
                }
            }
            return false;
        }

        /** A table, image, or chart whose own caption is missing or has no Table/Figure label. */
        private static boolean unlabelledCaption(Block b) {
            RichText caption = switch (b) {
                case Block.Table t -> t.caption();
                case Block.Image img -> img.caption();
                case Block.Chart c -> c.caption();
                default -> null;
            };
            return caption != null && captionOf(caption).caption().kind() == null;
        }

        /**
         * A table's caption, and the figure captions MinerU put in front of it. Each caption line is
         * one span, so labels are found per span, not in the joined text (where "...ActuatorTable 1-47"
         * has no space before the label). The first Table segment is the caption, else the first
         * Figure segment, else all of it; unlabelled spans stay with it, after it. Figure segments
         * before a Table segment belong to the figure above, which MinerU left uncaptioned.
         */
        static SplitCaption captionOf(RichText text) {
            // A caption holding two Table labels names two tables; the extra ones are returned apart
            // (forward), and the caller keeps them in the caption when no table follows to take them.
            List<List<String>> segments = new ArrayList<>();
            List<String> unlabelled = new ArrayList<>();
            for (var span : text.spans()) {
                String line = clean(span.content());
                if (line.isEmpty()) {
                    continue;
                }
                if (Caption.parse(line).kind() != null) {
                    segments.add(new ArrayList<>(List.of(line)));
                } else if (segments.isEmpty()) {
                    unlabelled.add(line);
                } else {
                    segments.getLast().add(line);
                }
            }
            if (segments.isEmpty()) {
                return new SplitCaption(Caption.parse(clean(text.plain())), List.of(), List.of());
            }
            int primary = 0;
            for (int s = 0; s < segments.size(); s++) {
                if (Caption.parse(segments.get(s).getFirst()).kind() == Caption.Kind.TABLE) {
                    primary = s;
                    break;
                }
            }
            boolean table = Caption.parse(segments.get(primary).getFirst()).kind() == Caption.Kind.TABLE;
            List<String> main = new ArrayList<>(segments.get(primary));
            List<Caption> strays = new ArrayList<>();
            List<Caption> forward = new ArrayList<>();
            for (int s = 0; s < segments.size(); s++) {
                if (s == primary) {
                    continue;
                }
                Caption c = Caption.parse(String.join(" ", segments.get(s)));
                if (table && s < primary && c.kind() == Caption.Kind.FIGURE) {
                    strays.add(c);
                } else if (table && s > primary && c.kind() == Caption.Kind.TABLE) {
                    forward.add(c);
                } else {
                    main.addAll(segments.get(s));
                }
            }
            main.addAll(unlabelled);
            return new SplitCaption(Caption.parse(String.join(" ", main)), strays, forward);
        }

        /**
         * @param strays  figure captions that belong to the block before the table
         * @param forward further table captions, which belong to the tables after it on the page
         */
        record SplitCaption(Caption caption, List<Caption> strays, List<Caption> forward) {
        }

        /**
         * Gives a figure caption found in a table's caption to the block above it on the same page,
         * when that block is an uncaptioned figure or table.
         *
         * @return false when there is no such block, so the caller keeps the text
         */
        private boolean giveToPrevious(Caption figureCaption, int page) {
            Unit last = lastUnit();
            if (last instanceof Unit.Figure f && f.caption().isEmpty() && f.ref().pageIdx() == page) {
                replaceLast(new Unit.Figure(f.kind(), figureCaption, f.footnote(), f.imagePath(), f.text(), false, f.ref()));
                return true;
            }
            if (last instanceof Unit.Table t && t.caption().isEmpty() && t.lastPage() == page) {
                replaceLast(new Unit.Table(figureCaption, t.footnote(), t.table(), t.parts()));
                return true;
            }
            return false;
        }

        // ------------------------------------------------------------ tables

        private void table(Block.Table t) {
            SplitCaption split = captionOf(t.caption());
            Caption caption = split.caption();
            for (Caption stray : split.strays()) {
                if (!giveToPrevious(stray, t.ref().pageIdx())) {
                    caption = Caption.parse(caption.text() + " " + stray.text());
                }
            }
            caption = forwardedCaption(caption, t.ref().pageIdx());
            if (!split.forward().isEmpty()) {
                if (tableFollowsOnPage(current)) {
                    forwarded.addAll(split.forward());
                    forwardedPage = t.ref().pageIdx();
                } else {
                    for (Caption c : split.forward()) {
                        caption = Caption.parse(caption.text() + " " + c.text());
                    }
                }
            }
            caption = takeCaption(caption);
            HtmlTable grid = HtmlTable.parse(t.html());
            ElementRef ref = t.ref();
            Unit.Table previous = lastUnit() instanceof Unit.Table p ? p : null;
            boolean nextPage = previous != null
                    && ref.pageIdx() > previous.lastPage()
                    && ref.pageIdx() - previous.lastPage() <= MAX_TABLE_PAGE_GAP;
            // Sheets of a figure are separate drawings that share a label, so a label match needs the same sheet.
            boolean labelSaysContinued = caption.continued() || (previous != null && caption.sameLabel(previous.caption())
                    && Objects.equals(caption.sheet(), previous.caption().sheet()));

            if (grid.isEmpty()) {
                if (nextPage && (caption.isEmpty() || labelSaysContinued)) {
                    Unit.TablePart.Status status = absorbedContinuations(previous)
                            ? Unit.TablePart.Status.MERGED_INTO_FIRST : Unit.TablePart.Status.NOT_EXTRACTED;
                    replaceLast(withPart(previous, previous.table(), new Unit.TablePart(ref, t.imagePath(), status, grid)));
                } else {
                    add(new Unit.Table(caption, clean(t.footnote().plain()), grid,
                            List.of(new Unit.TablePart(ref, t.imagePath(), Unit.TablePart.Status.NOT_EXTRACTED, grid))));
                }
                return;
            }
            boolean sameShapeAtTop = caption.isEmpty() && previous != null && !previous.table().isEmpty()
                    && previous.table().columnCount() == grid.columnCount() && ref.bbox().y0() < TABLE_TOP_OF_PAGE;
            if (nextPage && (labelSaysContinued || sameShapeAtTop)) {
                replaceLast(withPart(named(previous, caption), previous.table().append(grid),
                        new Unit.TablePart(ref, t.imagePath(), Unit.TablePart.Status.EXTRACTED, grid)));
            } else {
                add(new Unit.Table(caption, clean(t.footnote().plain()), grid,
                        List.of(new Unit.TablePart(ref, t.imagePath(), Unit.TablePart.Status.EXTRACTED, grid))));
            }
        }

        /**
         * The caption of a table when an earlier table on the page passed table labels on: the first
         * of them, followed by the table's own unlabelled text ("NOTE: ..."). A table with a label of
         * its own passes it on to the next table when another follows on the page, because MinerU
         * shifted each caption by one table; otherwise it keeps its own and the rest are dropped,
         * as the shift did not hold.
         */
        private Caption forwardedCaption(Caption own, int page) {
            if (forwarded.isEmpty()) {
                return own;
            }
            if (forwardedPage != page) {
                forwarded.clear();
                return own;
            }
            if (own.kind() == Caption.Kind.TABLE) {
                if (!tableFollowsOnPage(current)) {
                    forwarded.clear();
                    return own;
                }
                forwarded.add(own);
                return forwarded.removeFirst();
            }
            Caption next = forwarded.removeFirst();
            return own.isEmpty() ? next : Caption.parse(next.text() + " " + own.text());
        }

        /**
         * Whether the extracted parts hold more rows than their boxes can show, which means MinerU
         * moved the rows of the following pages into them. Errs toward "not extracted", so a doubtful
         * table is re-extracted rather than silently incomplete.
         */
        private static boolean absorbedContinuations(Unit.Table table) {
            int height = table.parts().stream()
                    .filter(p -> p.status() == Unit.TablePart.Status.EXTRACTED)
                    .mapToInt(p -> p.ref().bbox().height())
                    .sum();
            return table.table().rowCount() * MIN_ROW_HEIGHT > height;
        }

        /**
         * An uncaptioned table continued on a page whose caption names it ("Table 2-41 ... -
         * Continued") takes that name without the continuation words. MinerU sometimes reads a first
         * page's caption out of order, before a figure between it and the table, so the continuation
         * page is the only place the table is named.
         */
        private static Unit.Table named(Unit.Table previous, Caption continuation) {
            if (!previous.caption().isEmpty() || continuation.kind() == null) {
                return previous;
            }
            String base = TextRules.continuation(continuation.text())
                    .map(r -> ((LineRole.Continuation) r).baseTitle())
                    .orElse(continuation.text());
            return new Unit.Table(Caption.parse(base), previous.footnote(), previous.table(), previous.parts());
        }

        private static Unit.Table withPart(Unit.Table t, HtmlTable grid, Unit.TablePart part) {
            List<Unit.TablePart> parts = new ArrayList<>(t.parts());
            parts.add(part);
            return new Unit.Table(t.caption(), t.footnote(), grid, parts);
        }

        private void replaceLast(Unit unit) {
            List<Unit> units = stack.getLast().units;
            units.set(units.size() - 1, unit);
        }

        private void reportIncompleteTables(Section section) {
            for (Unit u : section.units()) {
                if (u instanceof Unit.Table t && !t.complete()) {
                    String pages = t.parts().stream()
                            .filter(p -> p.status() == Unit.TablePart.Status.NOT_EXTRACTED)
                            .map(p -> pageLabels.getOrDefault(p.ref().pageIdx(), String.valueOf(p.ref().pageIdx() + 1)))
                            .collect(Collectors.joining(", "));
                    String name = t.caption().isEmpty() ? "Table" : t.caption().text();
                    diagnostics.add(new Diagnostic(Diagnostic.Code.TABLE_NOT_EXTRACTED,
                            name + ": no rows extracted on page(s) " + pages, t.refs().getFirst()));
                }
            }
            section.children().forEach(this::reportIncompleteTables);
        }

        // ------------------------------------------------------------ document metadata

        private @Nullable String documentTitle() {
            return list.pages().stream().limit(3)
                    .flatMap(p -> p.blocks().stream())
                    .filter(b -> b instanceof Block.Title)
                    .map(b -> clean(((Block.Title) b).text().plain()))
                    .filter(s -> !s.isEmpty())
                    .findFirst().orElse(null);
        }

        private @Nullable String documentId() {
            long pages = list.pages().stream().filter(p -> !p.blocks().isEmpty()).count();
            Map<String, Long> counts = list.blocks()
                    .filter(b -> b instanceof Block.PageFurniture f && f.kind() == Block.FurnitureKind.HEADER)
                    .map(b -> clean(((Block.PageFurniture) b).text().plain()))
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
            return counts.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .filter(e -> e.getValue() >= pages * DOCUMENT_ID_MIN_SHARE)
                    .map(Map.Entry::getKey)
                    .orElse(null);
        }

        private static String clean(String s) {
            return StringCleaner.clean(s);
        }
    }
}
