package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.chunking.ChunkSources.StoredImage;
import net.peaxy.gata.intake.chunking.ChunkSources.StoredTable;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfile.Exclusion;
import net.peaxy.gata.intake.extraction.structure.MarkdownRenderer;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.DrawingTableSerializer;
import net.peaxy.gata.intake.extraction.table.LayoutText;
import net.peaxy.gata.intake.extraction.table.TableRowSerializer;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

/**
 * Splits a structured document into retrieval chunks (step 400). Pure: everything it needs is passed
 * in, so every rule is tested on hand-built documents.
 *
 * <p><b>Rules</b> (docs/intake/chunking.md):
 * <ol>
 * <li>Sections are boundaries: a section's own units are packed before its children, and a chunk
 *     never mixes sections, except small leaf sections joined under their parent (rule 6).</li>
 * <li>Units that must stay together are grouped first: an admonition with what follows it (it
 *     qualifies that step), and a paragraph ending in ":" with what follows it (its list or steps).</li>
 * <li>Groups fill a chunk until it reaches {@code targetTokens}; no chunk passes {@code maxTokens}.</li>
 * <li>A group larger than a chunk is split by {@link TextSplitter}: between items and lines first,
 *     then sentences, with {@code overlapTokens} repeated between parts.</li>
 * <li>A table with at most {@code tableInlineMaxRows} rows that fits stays in the text as a GFM
 *     table. A larger one leaves a line in the text naming it, and its own chunks (description,
 *     rows) follow the chunk that holds that line. Drawing tables always get their own chunks;
 *     layout tables are text.</li>
 * <li>A leaf section with less than {@code minTokens} of content is joined with its next sibling,
 *     under the parent's breadcrumb, each joined section's heading opening its part.</li>
 * <li>Units excluded by the profile (navigation, references, decorative images) are dropped.</li>
 * </ol>
 *
 * <p>Every chunk's embedded text (header and text) is counted by the model's tokenizer and never
 * exceeds {@code maxTokens}. Chunks come out in document order with ordinals from 1. A document
 * without pages (an authored file) gets chunks without page labels.
 *
 * <p>An uploaded image has no structure to walk: {@link #uploadedImage} makes its FIGURE chunk with
 * the same text a figure inside a document gets ({@link #figureText}).
 */
public final class Chunker {

    /** Version of these rules, stored with every chunk. Raise it when a change alters chunk text. */
    public static final String VERSION = "1";

    /** Element index of an uploaded image: step 300 describes the uploaded file itself as element 0. */
    public static final int UPLOADED_IMAGE_ELEMENT = 0;

    /**
     * First line of an uploaded image's FIGURE text, where a document's figure has its caption or
     * page. The file name is already the header, so repeating it here would only weigh the name twice.
     */
    static final String UPLOADED_IMAGE_NAME = "Image";

    /** One group of units that stays together, rendered. */
    private record Group(String text, int tokens, List<ElementRef> refs, List<ChunkDraft> detached) {
    }

    /** A unit rendered for the text flow; binding units stay with the unit after them. */
    private record Item(String text, boolean binding, List<ElementRef> refs, List<ChunkDraft> detached) {
    }

    /** A leaf section's content, numbered, before it is packed alone or joined with its siblings. */
    private record Leaf(Section section, int sectionNo, String heading, List<Item> items, int tokens) {
    }

    /** Where chunks of a packed run of units belong. */
    private record Place(int sectionNo, String sectionPath, String header) {
    }

    private final StructuredDocument doc;
    private final String documentLine;
    private final ChunkSources sources;
    private final ChunkSettings settings;
    private final TokenCounter tokens;
    private final int separatorTokens;
    private final List<ChunkDraft> out = new ArrayList<>();
    private int sectionCounter;

    private Chunker(StructuredDocument doc, String documentLine, ChunkSources sources, ChunkSettings settings,
                    TokenCounter tokens) {
        this.doc = doc;
        this.documentLine = documentLine.strip();
        this.sources = sources;
        this.settings = settings;
        this.tokens = tokens;
        this.separatorTokens = Math.max(1, tokens.count(ChunkText.SEPARATOR));
    }

    /**
     * @param documentLine first line of every header: document id and title ("SG818-SZ-MMM-030
     *                     Platform Maintenance Manual"), so a chunk found alone still says what it is from
     */
    public static List<ChunkDraft> chunk(StructuredDocument doc, String documentLine, ChunkSources sources,
                                         ChunkSettings settings, TokenCounter tokens) {
        Chunker c = new Chunker(doc, documentLine, sources, settings, tokens);
        c.visit(doc.root(), List.of());
        List<ChunkDraft> numbered = new ArrayList<>(c.out.size());
        for (int i = 0; i < c.out.size(); i++) {
            numbered.add(c.out.get(i).withOrdinal(i + 1));
        }
        return numbered;
    }

    // ---------------------------------------------------------------- uploaded images

    /**
     * The structure of an uploaded image (png, jpg): a root section with no units and no pages. The
     * image has no content list, so there is nothing to structure. Step 400 stores this root in
     * gata_sections with the image's chunks, so a hit on an uploaded image expands to its section
     * like any other hit.
     */
    public static StructuredDocument uploadedImageDocument() {
        return new StructuredDocument(null, null, "none",
                new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of()), Map.of(), List.of(), false);
    }

    /**
     * The chunks of an uploaded image: its step 300 description as FIGURE text in the root section,
     * under the document line alone. The text is written exactly as for a figure inside a document,
     * so an uploaded picture and the same picture in a manual are found by the same words. One chunk
     * unless the description is longer than a chunk. Empty for an image step 300 judged decorative or
     * left without a description, which a document's figure would not get a chunk for either.
     *
     * @param documentLine the file name without its extension: an image has no printed id or title
     */
    public static List<ChunkDraft> uploadedImage(String documentLine, StoredImage image, ChunkSettings settings,
                                                 TokenCounter tokens) {
        if (image.decorative() || image.description().isEmpty()) {
            return List.of();
        }
        StructuredDocument doc = uploadedImageDocument();
        Chunker c = new Chunker(doc, documentLine, ChunkSources.NONE, settings, tokens);
        Place root = c.place(0, List.of(), doc.root());
        List<String> parts = c.fit(figureText(UPLOADED_IMAGE_NAME, image), root.header());
        List<ChunkDraft> drafts = new ArrayList<>(parts.size());
        for (String part : parts) {
            drafts.add(c.build(ChunkKind.FIGURE, root.sectionNo(), root.sectionPath(), root.header(), part, 0, 0,
                    List.of(UPLOADED_IMAGE_ELEMENT), null).withOrdinal(drafts.size() + 1));
        }
        return drafts;
    }

    // ---------------------------------------------------------------- walking the tree

    /**
     * Depth first, numbering sections as {@code StructuredDocument.sections()} does, so section_no
     * points at the same section as that list's index.
     */
    private void visit(Section section, List<Section> ancestors) {
        int no = sectionCounter++;
        Place place = place(no, ancestors, section);
        pack(items(section.units(), place), place);

        List<Section> path = new ArrayList<>(ancestors);
        if (section.kind() != SectionKind.ROOT) {
            path.add(section);
        }
        List<Section> children = section.children();
        int i = 0;
        while (i < children.size()) {
            Section child = children.get(i);
            if (!child.children().isEmpty()) {
                visit(child, path);
                i++;
                continue;
            }
            i = leaves(children, i, path, place);
        }
    }

    /**
     * Packs the run of leaf sections starting at {@code from}: each alone when it has enough
     * content, small ones joined with the leaves after them while the result fits a chunk.
     *
     * @return index of the first child after the run
     */
    private int leaves(List<Section> children, int from, List<Section> path, Place parent) {
        int bodyMax = bodyMax(parent.header());
        List<Leaf> run = new ArrayList<>();
        int runTokens = 0;
        int i = from;
        while (i < children.size() && children.get(i).children().isEmpty()) {
            Leaf leaf = leaf(children.get(i), path);
            int cost = leaf.tokens() + tokens.count(leaf.heading()) + separatorTokens;
            if (run.isEmpty()) {
                run.add(leaf);
                runTokens = cost;
            } else if (runTokens < settings.minTokens() && runTokens + cost <= bodyMax) {
                run.add(leaf);
                runTokens += cost;
            } else {
                emitRun(run, parent);
                run = new ArrayList<>(List.of(leaf));
                runTokens = cost;
            }
            i++;
        }
        emitRun(run, parent);
        return i;
    }

    private Leaf leaf(Section section, List<Section> path) {
        int no = sectionCounter++;
        Place own = place(no, path, section);
        List<Item> items = items(section.units(), own);
        int t = items.stream().filter(it -> !it.text().isEmpty()).mapToInt(it -> tokens.count(it.text())).sum();
        return new Leaf(section, no, section.heading(), items, t);
    }

    /** One leaf is packed as its own section; several are packed together under their parent. */
    private void emitRun(List<Leaf> run, Place parent) {
        if (run.isEmpty()) {
            return;
        }
        if (run.size() == 1) {
            Leaf leaf = run.getFirst();
            pack(leaf.items(), placeOfLeaf(leaf, parent));
            return;
        }
        List<Item> joined = new ArrayList<>();
        for (Leaf leaf : run) {
            joined.add(new Item(leaf.heading(), true, leaf.section().units().isEmpty() ? List.of()
                    : List.of(leaf.section().units().getFirst().refs().getFirst()), List.of()));
            joined.addAll(leaf.items());
        }
        pack(joined, parent);
    }

    private Place placeOfLeaf(Leaf leaf, Place parent) {
        String path = parent.sectionPath().isEmpty() ? leaf.heading() : parent.sectionPath() + " > " + leaf.heading();
        return new Place(leaf.sectionNo(), path, header(path));
    }

    private Place place(int no, List<Section> ancestors, Section section) {
        String path = breadcrumb(ancestors, section);
        return new Place(no, path, header(path));
    }

    /** "CHAPTER 6 ... > 6-4 ... > 6-4.3 ...", as StructuredDocument.SectionPath.breadcrumb() writes it. */
    private static String breadcrumb(List<Section> ancestors, Section section) {
        List<Section> all = new ArrayList<>(ancestors);
        if (section.kind() != SectionKind.ROOT) {
            all.add(section);
        }
        return all.stream().map(Section::heading).collect(Collectors.joining(" > "));
    }

    /**
     * Document line and breadcrumb. A breadcrumb that would take half the chunk keeps only the
     * section's own heading, so deep trees with long titles still leave room for text.
     */
    private String header(String sectionPath) {
        String full = join(documentLine, sectionPath);
        if (tokens.count(full) <= settings.maxTokens() / 2) {
            return full;
        }
        int last = sectionPath.lastIndexOf(" > ");
        return join(documentLine, last < 0 ? sectionPath : sectionPath.substring(last + 3));
    }

    private static String join(String first, String second) {
        if (first.isEmpty()) {
            return second;
        }
        return second.isEmpty() ? first : first + "\n" + second;
    }

    // ---------------------------------------------------------------- units

    private List<Item> items(List<Unit> units, Place place) {
        List<Item> items = new ArrayList<>(units.size());
        for (Unit unit : units) {
            Item item = item(unit, place);
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    /** A unit as it appears in the text, with the chunks of its own that follow; null when dropped. */
    private @Nullable Item item(Unit unit, Place place) {
        return switch (unit) {
            case Unit.Prose p -> p.text().isBlank() ? null
                    : new Item(p.text().strip(), p.text().strip().endsWith(":"), p.refs(), List.of());
            case Unit.Admonition a -> new Item(MarkdownRenderer.render(doc, a), true, a.refs(), List.of());
            case Unit.ListUnit l -> l.references() && settings.excludes(Exclusion.REFERENCES) ? null
                    : new Item(MarkdownRenderer.render(doc, l), false, l.refs(), List.of());
            case Unit.Table t -> table(t, place);
            case Unit.Figure f -> figure(f, place);
            case Unit.Equation e -> new Item(MarkdownRenderer.render(doc, e), false, e.refs(), List.of());
            case Unit.Code c -> new Item(MarkdownRenderer.render(doc, c), false, c.refs(), List.of());
            case Unit.Navigation n -> settings.excludes(Exclusion.NAVIGATION) || n.entries().isEmpty() ? null
                    : new Item(String.join("\n", n.entries()), false, n.refs(), List.of());
        };
    }

    private @Nullable Item figure(Unit.Figure f, Place place) {
        StoredImage image = sources.image(f.ref().elementIndex());
        boolean decorative = image != null ? image.decorative() : f.decorativeCandidate();
        if (decorative && settings.excludes(Exclusion.DECORATIVE_IMAGES)) {
            return null;
        }
        String caption = f.caption().isEmpty() ? "" : f.caption().text();
        String inline = join(caption, f.text().strip()).strip();
        List<ChunkDraft> detached = new ArrayList<>();
        if (image != null && !image.decorative() && !image.description().isEmpty()) {
            String page = doc.pageLabel(f.ref().pageIdx());
            String name = !caption.isEmpty() ? caption : page.isEmpty() ? "Figure" : "Figure on page " + page;
            for (String part : fit(figureText(name, image), place.header())) {
                detached.add(draft(ChunkKind.FIGURE, place, part, f.refs(), null));
            }
        }
        if (inline.isEmpty() && detached.isEmpty()) {
            return null;
        }
        return new Item(inline, false, f.refs(), detached);
    }

    /**
     * A FIGURE chunk's text: the figure's name (its caption, where it is, or "Image" for an upload),
     * then step 300's title and description, the text read in the image, and its callouts. One
     * definition for document figures and uploaded images, so both are worded alike.
     */
    static String figureText(String name, StoredImage image) {
        StringBuilder text = new StringBuilder(name).append('\n');
        if (!image.title().isEmpty()) {
            text.append(image.title().replaceAll("\\.$", "")).append(". ");
        }
        text.append(image.description());
        if (!image.visibleText().isEmpty()) {
            text.append("\nText in the image: ").append(image.visibleText());
        }
        if (!image.labels().isEmpty()) {
            text.append("\nCallouts: ").append(String.join("; ", image.labels()));
        }
        return text.toString();
    }

    /**
     * A table in the text, as the stored table step 320 wrote (named columns, repaired rows, rows
     * re-read by step 310) when there is one, else as MinerU's grid.
     */
    private Item table(Unit.Table t, Place place) {
        StoredTable stored = sources.table(t.refs().getFirst().elementIndex());
        if (stored == null) {
            return new Item(MarkdownRenderer.render(doc, t), false, t.refs(), List.of());
        }
        String caption = stored.caption() == null || stored.caption().isBlank() ? "" : "**" + stored.caption().strip() + "**\n";
        return switch (stored.category()) {
            case LAYOUT -> new Item((caption + LayoutText.render(stored.headerRows(), stored.rows())).strip(), false,
                    t.refs(), List.of());
            case DRAWING -> new Item(reference(stored, "drawing table"), false, t.refs(), drawing(stored, place));
            case REAL_COMPLETE, REAL_INCOMPLETE, IMAGE_TABLE -> dataTable(stored, caption, t, place);
        };
    }

    private Item dataTable(StoredTable stored, String caption, Unit.Table t, Place place) {
        if (!stored.rows().isEmpty() && !stored.headerCollapsed() && stored.rows().size() <= settings.tableInlineMaxRows()) {
            String inline = caption + TableText.gfm(stored.columns(), stored.rows())
                    + (stored.incomplete() ? "\n_[Rows on some pages of this table were not extracted.]_" : "");
            if (tokens.count(inline) <= bodyMax(place.header())) {
                List<ChunkDraft> description = serialized(stored, place).stream()
                        .filter(c -> c.kind() == ChunkKind.TABLE_DESCRIPTION).toList();
                return new Item(inline.strip(), false, t.refs(), description);
            }
        }
        if (stored.rows().isEmpty() || stored.headerCollapsed()) {
            String why = stored.headerCollapsed() ? "its header could not be read" : "its rows were not extracted";
            return new Item("[" + stored.name() + ": " + why + "]", false, t.refs(), serialized(stored, place));
        }
        return new Item(reference(stored, "table"), false, t.refs(), serialized(stored, place));
    }

    /** The line left in the text where a table's own chunks go, so the text still says the table is there. */
    private static String reference(StoredTable stored, String what) {
        return "[" + stored.name() + ": " + stored.rows().size() + " rows, in the " + what + " chunks that follow]";
    }

    private List<ChunkDraft> serialized(StoredTable stored, Place place) {
        TableRowSerializer.Input input = new TableRowSerializer.Input(stored.name(), stored.sectionPath(),
                stored.pageLabels(), stored.titles(), stored.columns(), stored.rows(), stored.description());
        List<TableRowSerializer.Chunk> chunks = fitTable(maxChars -> TableRowSerializer.serialize(input, maxChars));
        List<ChunkDraft> drafts = new ArrayList<>(chunks.size());
        for (TableRowSerializer.Chunk c : chunks) {
            ChunkKind kind = c.kind() == TableRowSerializer.Chunk.Kind.DESCRIPTION
                    ? ChunkKind.TABLE_DESCRIPTION : ChunkKind.TABLE_ROWS;
            drafts.addAll(tableDrafts(kind, stored, c, place));
        }
        return drafts;
    }

    private List<ChunkDraft> drawing(StoredTable stored, Place place) {
        StoredImage figure = stored.figureElementIndex() == null ? null : sources.image(stored.figureElementIndex());
        DrawingTableSerializer.Input input = new DrawingTableSerializer.Input(stored.name(), stored.sectionPath(),
                stored.pageLabels(), stored.titles(), stored.columns(), stored.rows(), stored.headerCollapsed(),
                figure == null || figure.description().isEmpty() ? null
                        : new DrawingTableSerializer.Figure(figure.title(), figure.description(), figure.labels()));
        List<ChunkDraft> drafts = new ArrayList<>();
        for (TableRowSerializer.Chunk c : fitTable(maxChars -> DrawingTableSerializer.serialize(input, maxChars))) {
            drafts.addAll(tableDrafts(ChunkKind.DRAWING, stored, c, place));
        }
        return drafts;
    }

    /**
     * The table serializers limit chunks by characters, and characters per token vary with the text
     * (part numbers split into many tokens). Starts at four characters a token and shrinks the limit
     * by the overshoot until every chunk fits; a single row still too long is split later by lines.
     */
    private List<TableRowSerializer.Chunk> fitTable(IntFunction<List<TableRowSerializer.Chunk>> serialize) {
        int bodyMax = bodyMax(documentLine);
        int maxChars = bodyMax * 4;
        List<TableRowSerializer.Chunk> chunks = serialize.apply(maxChars);
        for (int attempt = 0; attempt < 6; attempt++) {
            int worst = chunks.stream().mapToInt(c -> tokens.count(c.text())).max().orElse(0);
            if (worst <= bodyMax || maxChars <= 200) {
                break;
            }
            maxChars = Math.max(200, (int) (maxChars * (bodyMax / (double) worst) * 0.95));
            chunks = serialize.apply(maxChars);
        }
        return chunks;
    }

    /** Table chunks carry the document line only: the serializers write the table's own name, section, and pages. */
    private List<ChunkDraft> tableDrafts(ChunkKind kind, StoredTable stored, TableRowSerializer.Chunk c, Place place) {
        List<Integer> pages = c.pageIdxs().isEmpty() ? List.of(stored.firstPageIdx(), stored.lastPageIdx()) : c.pageIdxs();
        List<ChunkDraft> drafts = new ArrayList<>();
        for (String part : fit(c.text(), documentLine)) {
            drafts.add(build(kind, place.sectionNo(), place.sectionPath(), documentLine, part,
                    pages.getFirst(), pages.getLast(), stored.elementIndexes(), stored.id()));
        }
        return drafts;
    }

    // ---------------------------------------------------------------- packing

    /** Joins binding items with what follows them, then fills chunks with the groups. */
    private void pack(List<Item> items, Place place) {
        int bodyMax = bodyMax(place.header());
        int headerTokens = place.header().isEmpty() ? 0 : tokens.count(place.header()) + separatorTokens;
        List<Group> buffer = new ArrayList<>();
        List<ChunkDraft> pending = new ArrayList<>();
        int bufferTokens = 0;
        for (Group g : groups(items)) {
            if (g.text().isEmpty()) {
                // Nothing in the text (an uncaptioned figure), only chunks of its own.
                if (buffer.isEmpty()) {
                    out.addAll(g.detached());
                } else {
                    pending.addAll(g.detached());
                }
                continue;
            }
            if (g.tokens() > bodyMax) {
                flush(buffer, pending, place);
                bufferTokens = 0;
                for (String part : fit(g.text(), place.header())) {
                    emit(draft(ChunkKind.TEXT, place, part, g.refs(), null));
                }
                out.addAll(g.detached());
                continue;
            }
            if (!buffer.isEmpty() && (headerTokens + bufferTokens >= settings.targetTokens()
                    || bufferTokens + separatorTokens + g.tokens() > bodyMax)) {
                flush(buffer, pending, place);
                bufferTokens = 0;
            }
            bufferTokens += (buffer.isEmpty() ? 0 : separatorTokens) + g.tokens();
            buffer.add(g);
            pending.addAll(g.detached());
        }
        flush(buffer, pending, place);
    }

    private List<Group> groups(List<Item> items) {
        List<Group> groups = new ArrayList<>();
        List<Item> current = new ArrayList<>();
        for (Item item : items) {
            current.add(item);
            if (!item.binding()) {
                groups.add(group(current));
                current = new ArrayList<>();
            }
        }
        if (!current.isEmpty()) {
            groups.add(group(current)); // a trailing admonition or lead-in has nothing to bind to
        }
        return groups;
    }

    private Group group(List<Item> items) {
        String text = items.stream().map(Item::text).filter(t -> !t.isEmpty()).collect(Collectors.joining(ChunkText.SEPARATOR));
        List<ElementRef> refs = items.stream().flatMap(i -> i.refs().stream()).toList();
        List<ChunkDraft> detached = items.stream().flatMap(i -> i.detached().stream()).toList();
        return new Group(text, text.isEmpty() ? 0 : tokens.count(text), refs, detached);
    }

    /** Emits the buffered groups as one chunk, then the table and figure chunks they announced. */
    private void flush(List<Group> buffer, List<ChunkDraft> pending, Place place) {
        if (!buffer.isEmpty()) {
            String text = buffer.stream().map(Group::text).collect(Collectors.joining(ChunkText.SEPARATOR));
            List<ElementRef> refs = buffer.stream().flatMap(g -> g.refs().stream()).toList();
            for (String part : fit(text, place.header())) {
                emit(draft(ChunkKind.TEXT, place, part, refs, null));
            }
            buffer.clear();
        }
        out.addAll(pending);
        pending.clear();
    }

    private void emit(ChunkDraft draft) {
        out.add(draft);
    }

    /**
     * The text in parts that fit with the header. Group sums are estimates (tokens at a join can
     * merge), so the full embedded text is counted and split again when it is over.
     */
    private List<String> fit(String text, String header) {
        int bodyMax = bodyMax(header);
        if (tokens.count(ChunkText.embedText(header, text)) <= settings.maxTokens()) {
            return List.of(text);
        }
        int limit = bodyMax;
        for (int attempt = 0; attempt < 5; attempt++) {
            List<String> parts = TextSplitter.split(text, limit, settings.overlapTokens(), tokens);
            if (parts.stream().allMatch(p -> tokens.count(ChunkText.embedText(header, p)) <= settings.maxTokens())) {
                return parts;
            }
            limit = Math.max(16, limit - Math.max(8, limit / 20));
        }
        throw new IllegalStateException("Cannot fit text under " + settings.maxTokens() + " tokens with header '" + header + "'");
    }

    /** Tokens left for text under this header. */
    private int bodyMax(String header) {
        int headerTokens = header.isEmpty() ? 0 : tokens.count(header) + separatorTokens;
        return Math.max(16, settings.maxTokens() - headerTokens);
    }

    private ChunkDraft draft(ChunkKind kind, Place place, String text, List<ElementRef> refs, @Nullable UUID tableId) {
        int first = refs.stream().mapToInt(ElementRef::pageIdx).min().orElse(0);
        int last = refs.stream().mapToInt(ElementRef::pageIdx).max().orElse(first);
        List<Integer> elements = refs.stream().map(ElementRef::elementIndex).toList();
        return build(kind, place.sectionNo(), place.sectionPath(), place.header(), text, first, last, elements, tableId);
    }

    private ChunkDraft build(ChunkKind kind, int sectionNo, String sectionPath, String header, String text,
                             int firstPage, int lastPage, List<Integer> elements, @Nullable UUID tableId) {
        List<String> labels = new ArrayList<>();
        for (int p = firstPage; p <= lastPage; p++) {
            String label = doc.pageLabel(p);
            if (!label.isEmpty()) { // an authored document or an uploaded image has no pages
                labels.add(label);
            }
        }
        String body = text.strip();
        return new ChunkDraft(0, kind, sectionNo, sectionPath, header, body,
                tokens.count(ChunkText.embedText(header, body)), firstPage, lastPage, labels,
                List.copyOf(new TreeSet<>(elements)), tableId);
    }
}
