package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.chunking.ChunkText;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import net.peaxy.gata.intake.mineru.content.RichText;
import net.peaxy.gata.intake.mineru.content.Span;
import org.jspecify.annotations.Nullable;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Chunks a document the way a typical simple RAG pipeline does ({@link BaselineLevel#SIMPLE}): the
 * parser's text in reading order, cut into windows of a fixed size with some overlap. Pure, so
 * every rule is unit tested.
 *
 * <p><b>Text.</b> What MinerU returned, as its own Markdown would show it: titles, paragraphs, lists,
 * contents pages, formulas, code, tables as rows, captions and footnotes. Page headers, footers,
 * page numbers, margin text and page footnotes are left out, as MinerU's Markdown leaves them out.
 * An image adds its caption only. Nothing is repaired, filtered or joined across pages.
 *
 * <p><b>Windows.</b> Prose is cut into sentences; lists, tables and code into lines. Pieces fill a
 * chunk while its embedded text (header included) stays within {@link Settings#targetTokens()}. The
 * next chunk starts with the last whole pieces of the one before, up to
 * {@link Settings#overlapTokens()}. A heading is text like any other and starts nothing.
 */
public final class SimpleChunker {

    /** Version of these rules, stored with every build. Raise it when a change alters chunk text. */
    public static final String VERSION = "1";

    /** Smallest target that leaves room for a header and some text. */
    public static final int MIN_TARGET_TOKENS = 64;

    /**
     * @param targetTokens  most tokens of a chunk's embedded text
     * @param overlapTokens most tokens repeated from the chunk before
     */
    public record Settings(int targetTokens, int overlapTokens) {

        public Settings {
            if (targetTokens < MIN_TARGET_TOKENS) {
                throw new IllegalArgumentException("targetTokens must be at least " + MIN_TARGET_TOKENS + ", not "
                        + targetTokens);
            }
            if (overlapTokens < 0 || overlapTokens > targetTokens / 2) {
                throw new IllegalArgumentException("overlapTokens must be 0 to half of targetTokens, not " + overlapTokens);
            }
        }

        /**
         * The configured sizes within what the embedding model takes.
         *
         * @param budget tokens a chunk's embedded text may have, as {@code ChunkSettings.of} takes it
         */
        public static Settings of(BaselineProperties.Simple configured, int budget) {
            int target = Math.min(configured.targetTokens(), budget);
            return new Settings(target, Math.min(configured.overlapTokens(), target / 2));
        }
    }

    /** A block's text; prose is cut into sentences, anything else into lines only. */
    private record BlockText(String text, boolean prose) {
    }

    /**
     * The smallest unit a window moves by.
     *
     * @param before what separates it from the piece before when both are in one chunk
     */
    private record Piece(String text, String before, int pageIdx, int elementIndex) {
    }

    private final String header;
    private final IntFunction<String> pageLabel;
    private final Settings settings;
    private final TokenCounter tokens;

    private SimpleChunker(String header, IntFunction<String> pageLabel, Settings settings, TokenCounter tokens) {
        this.header = header;
        this.pageLabel = pageLabel;
        this.settings = settings;
        this.tokens = tokens;
    }

    /**
     * @param list      the parser's own text ({@code ContentLists.loadOriginal}), without step 205's replacements
     * @param fileName  the header of every chunk, the metadata a simple pipeline attaches. Left out when
     *                  it would take more than half of a chunk
     * @param pageLabel printed label per page index, empty for a page without one:
     *                  {@code StructuredDocument.pageLabel} of the same run, so questions are graded by
     *                  the same labels on every level
     */
    public static List<BaselineDraft> chunk(ContentList list, String fileName, IntFunction<String> pageLabel,
                                            Settings settings, TokenCounter tokens) {
        String name = clean(fileName).strip();
        String header = tokens.count(name) > settings.targetTokens() / 2 ? "" : name;
        SimpleChunker chunker = new SimpleChunker(header, pageLabel, settings, tokens);
        return chunker.pack(chunker.pieces(list));
    }

    // ---------------------------------------------------------------- text of the blocks

    /** The block as MinerU's Markdown shows it; empty for what that leaves out. */
    private static BlockText textOf(Block block) {
        return switch (block) {
            case Block.Title t -> prose(t.text().markdown());
            case Block.Paragraph p -> prose(p.text().markdown());
            case Block.Unknown u -> prose(u.text().markdown());
            case Block.Seal s -> prose(s.text().markdown());
            case Block.Image i -> prose(lines(annotation(i.caption()), annotation(i.footnote())));
            case Block.Chart c -> prose(lines(annotation(c.caption()), c.content(), annotation(c.footnote())));
            case Block.ListBlock l -> verbatim(rows(l.items()));
            case Block.IndexBlock i -> verbatim(rows(i.entries()));
            case Block.Table t -> verbatim(lines(annotation(t.caption()), HtmlTable.parse(t.html()).toMarkdown(),
                    annotation(t.footnote())));
            case Block.Equation e -> verbatim(e.math().isBlank() ? "" : "$$" + e.math().strip() + "$$");
            case Block.Code c -> verbatim(lines(annotation(c.caption()), c.body().plain(), annotation(c.footnote())));
            case Block.PageFurniture f -> verbatim("");
        };
    }

    private static BlockText prose(String text) {
        return new BlockText(clean(text), true);
    }

    private static BlockText verbatim(String text) {
        return new BlockText(clean(text), false);
    }

    /** Postgres refuses a NUL in text; the only change made to what the parser returned. */
    private static String clean(String text) {
        return text.replace("\u0000", "");
    }

    private static String rows(List<RichText> items) {
        return items.stream().map(RichText::markdown).collect(Collectors.joining("\n"));
    }

    /** A caption's spans are its printed lines, which {@link RichText#plain()} would run together. */
    private static String annotation(RichText text) {
        return text.spans().stream().map(Span::content).map(String::strip).filter(s -> !s.isEmpty())
                .collect(Collectors.joining(" "));
    }

    private static String lines(String... parts) {
        return Stream.of(parts).filter(p -> !p.isBlank()).collect(Collectors.joining("\n"));
    }

    // ---------------------------------------------------------------- pieces

    private List<Piece> pieces(ContentList list) {
        List<Piece> pieces = new ArrayList<>();
        list.blocks().forEach(block -> {
            BlockText content = textOf(block);
            String before = "\n\n";
            for (String line : content.text().split("\n")) {
                for (String sentence : content.prose() ? sentences(line) : List.of(line.stripTrailing())) {
                    for (String part : fitting(sentence)) {
                        pieces.add(new Piece(part, before, block.ref().pageIdx(), block.ref().elementIndex()));
                        before = " ";
                    }
                }
                if (before.equals(" ")) {
                    before = "\n"; // the block has text, and its next line follows on a line of its own
                }
            }
        });
        return pieces;
    }

    private static List<String> sentences(String line) {
        BreakIterator it = BreakIterator.getSentenceInstance(Locale.ROOT);
        it.setText(line);
        List<String> out = new ArrayList<>();
        for (int start = it.first(), end = it.next(); end != BreakIterator.DONE; start = end, end = it.next()) {
            out.add(line.substring(start, end).strip());
        }
        return out;
    }

    /** The text whole when it fits a chunk, else in parts that do, cut at spaces where there are any. */
    private List<String> fitting(String text) {
        List<String> parts = new ArrayList<>();
        String rest = text;
        while (!rest.isBlank()) {
            if (fits(rest)) {
                parts.add(rest);
                break;
            }
            int lo = 1;
            int hi = rest.length() - 1;
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                if (fits(rest.substring(0, mid))) {
                    lo = mid;
                } else {
                    hi = mid - 1;
                }
            }
            int space = rest.lastIndexOf(' ', lo);
            int cut = space > 0 && !rest.substring(0, space).isBlank() ? space : lo;
            if (cut > 1 && Character.isLowSurrogate(rest.charAt(cut))) {
                cut--; // never between the two halves of one character
            }
            parts.add(rest.substring(0, cut).stripTrailing());
            rest = rest.substring(cut).stripLeading();
        }
        return parts;
    }

    private boolean fits(String text) {
        return tokens.count(ChunkText.embedText(header, text)) <= settings.targetTokens();
    }

    // ---------------------------------------------------------------- windows

    private List<BaselineDraft> pack(List<Piece> pieces) {
        List<BaselineDraft> out = new ArrayList<>();
        List<Piece> window = new ArrayList<>();
        for (Piece piece : pieces) {
            if (!window.isEmpty() && !fits(join(window, piece))) {
                out.add(draft(out.size() + 1, window));
                window = overlap(window, piece);
            }
            window.add(piece);
        }
        if (!window.isEmpty()) {
            out.add(draft(out.size() + 1, window));
        }
        return out;
    }

    /**
     * The closed window's last pieces, up to the overlap, that leave room for the next piece. Never
     * the whole window: the next chunk would then hold all of this one.
     */
    private List<Piece> overlap(List<Piece> closed, Piece next) {
        List<Piece> kept = new ArrayList<>();
        for (int i = closed.size() - 1; i > 0; i--) {
            List<Piece> longer = closed.subList(i, closed.size());
            if (tokens.count(join(longer, null)) > settings.overlapTokens() || !fits(join(longer, next))) {
                break;
            }
            kept = new ArrayList<>(longer);
        }
        return kept;
    }

    private static String join(List<Piece> pieces, @Nullable Piece next) {
        StringBuilder out = new StringBuilder();
        pieces.forEach(p -> append(out, p));
        if (next != null) {
            append(out, next);
        }
        return out.toString();
    }

    private static void append(StringBuilder out, Piece piece) {
        if (!out.isEmpty()) {
            out.append(piece.before());
        }
        out.append(piece.text());
    }

    private BaselineDraft draft(int ordinal, List<Piece> window) {
        String text = join(window, null).strip();
        int first = window.getFirst().pageIdx();
        int last = window.getLast().pageIdx(); // pieces are in page order
        List<String> labels = new ArrayList<>();
        for (int page = first; page <= last; page++) {
            String label = pageLabel.apply(page);
            if (!label.isEmpty()) {
                labels.add(label);
            }
        }
        List<Integer> elements = List.copyOf(window.stream().map(Piece::elementIndex)
                .collect(Collectors.toCollection(TreeSet::new)));
        return new BaselineDraft(ordinal, "", header, text, tokens.count(ChunkText.embedText(header, text)), first, last,
                labels, elements);
    }
}
