package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.extraction.textlayer.TextSourceComparison.Verdict;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import net.peaxy.gata.intake.mineru.content.Span;

import java.io.IOException;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Reads a content list's text blocks a second time, page by page, and decides for each whether the
 * second reading replaces MinerU's. The text-layer check reports the readings; step
 * {@code reread_text} (205) stores the replacements.
 *
 * <p>A reading replaces MinerU's text when all of these hold:
 * <ul>
 * <li>the letters are the same ({@link Verdict#SPACING}), so no character, value, or part number
 *     changes, only the word breaks;</li>
 * <li>the second reading has no more word pieces than MinerU's
 *     ({@link TextSourceComparison#fragments}), so a replacement never splits a word MinerU kept
 *     whole; on a tie (page labels, spaces before punctuation, words MinerU ran together) the text
 *     layer's breaks are taken, as a viewer places them;</li>
 * <li>the block is one whose whole text is one field: a paragraph, a title, or page furniture. An
 *     index block keeps one entry per printed line, which one box's text cannot give back.</li>
 * </ul>
 */
public final class BlockReadings {

    /**
     * A block worth reading, with MinerU's text.
     *
     * @param formula     MinerU read an inline formula as LaTeX, which no text layer holds: counted, not compared
     * @param replaceable the block's text is one field, so a replacement can stand in for it
     */
    public record Candidate(ElementRef ref, String kind, String text, boolean formula, boolean replaceable) {
    }

    /**
     * One block read twice.
     *
     * @param second       the second reading's text of the block's box
     * @param mineruSpaced MinerU's text is letter-spaced by the stage 0 rule
     * @param secondSpaced the second reading is letter-spaced by the same rule
     * @param replace      the second reading replaces MinerU's (see the class comment)
     */
    public record Reading(Candidate candidate, String second, Verdict verdict, boolean mineruSpaced,
                          boolean secondSpaced, boolean replace) {

        public int pageIdx() {
            return candidate.ref().pageIdx();
        }

        public int elementIndex() {
            return candidate.ref().elementIndex();
        }
    }

    /**
     * Totals over every block read.
     *
     * @param replaced     readings that replace MinerU's text
     * @param mineruSpaced blocks letter-spaced in MinerU's text
     * @param secondSpaced blocks letter-spaced in the second reading
     * @param withFormulas blocks not compared because of an inline formula
     * @param withoutBox   blocks not compared because MinerU gave no box
     */
    public record Counts(int blocks, Map<Verdict, Integer> verdicts, int replaced, int mineruSpaced, int secondSpaced,
                         int withFormulas, int withoutBox) {

        public Counts {
            verdicts = Collections.unmodifiableMap(new EnumMap<>(verdicts));
        }
    }

    private BlockReadings() {
    }

    /**
     * Reads every candidate block of pages {@code firstPage} to {@code lastPage} (0-based, inclusive)
     * and hands each reading to {@code sink}, in document order.
     *
     * @param keepRunning checked before each page; the step passes "do I still hold the lease"
     * @throws CancellationException when {@code keepRunning} turns false
     */
    public static Counts read(ContentList list, PageReader reader, int firstPage, int lastPage,
                              BooleanSupplier keepRunning, Consumer<Reading> sink) throws IOException {
        Map<Verdict, Integer> verdicts = new EnumMap<>(Verdict.class);
        for (Verdict v : Verdict.values()) {
            verdicts.put(v, 0);
        }
        int blocks = 0;
        int replaced = 0;
        int mineruSpaced = 0;
        int secondSpaced = 0;
        int formulas = 0;
        int withoutBox = 0;
        for (ContentList.Page page : list.pages()) {
            if (page.pageIdx() < firstPage || page.pageIdx() > lastPage) {
                continue;
            }
            if (!keepRunning.getAsBoolean()) {
                throw new CancellationException("Stopped reading the text layer at page index " + page.pageIdx());
            }
            Map<Integer, Candidate> candidates = new LinkedHashMap<>();
            for (Block block : page.blocks()) {
                Optional<Candidate> c = candidate(block);
                if (c.isEmpty()) {
                    continue;
                }
                if (c.get().formula()) {
                    formulas++;
                } else if (c.get().ref().bbox().equals(BBox.NONE)) {
                    withoutBox++;
                } else {
                    candidates.put(c.get().ref().elementIndex(), c.get());
                }
            }
            if (candidates.isEmpty()) {
                continue;
            }
            Map<Integer, String> read = reader.read(page.pageIdx(), candidates.values().stream()
                    .collect(Collectors.toMap(c -> c.ref().elementIndex(), c -> c.ref().bbox(), (a, b) -> a,
                            LinkedHashMap::new)));
            for (Candidate c : candidates.values()) {
                Reading r = reading(c, read.getOrDefault(c.ref().elementIndex(), ""));
                blocks++;
                verdicts.merge(r.verdict(), 1, Integer::sum);
                replaced += r.replace() ? 1 : 0;
                mineruSpaced += r.mineruSpaced() ? 1 : 0;
                secondSpaced += r.secondSpaced() ? 1 : 0;
                sink.accept(r);
            }
        }
        return new Counts(blocks, verdicts, replaced, mineruSpaced, secondSpaced, formulas, withoutBox);
    }

    static Reading reading(Candidate c, String second) {
        Verdict verdict = TextSourceComparison.compare(c.text(), second);
        boolean replace = c.replaceable() && verdict == Verdict.SPACING
                && TextSourceComparison.fragments(second) <= TextSourceComparison.fragments(c.text());
        return new Reading(c, second, verdict, TextSourceComparison.letterSpaced(c.text()),
                TextSourceComparison.letterSpaced(second), replace);
    }

    /** The blocks read here, with their kind as MinerU names it; others are left out. */
    static Optional<Candidate> candidate(Block block) {
        return switch (block) {
            case Block.Paragraph p -> of(p.ref(), "paragraph", List.of(p.text()), true);
            case Block.Title t -> of(t.ref(), "title", List.of(t.text()), true);
            case Block.IndexBlock i -> of(i.ref(), "index", i.entries(), false);
            case Block.PageFurniture f -> of(f.ref(), f.kind().name().toLowerCase(Locale.ROOT), List.of(f.text()), true);
            // A list has one box for several items; the others have readers of their own.
            case Block.ListBlock l -> Optional.empty();
            case Block.Table t -> Optional.empty();
            case Block.Image i -> Optional.empty();
            case Block.Chart c -> Optional.empty();
            case Block.Equation e -> Optional.empty();
            case Block.Code c -> Optional.empty();
            case Block.Seal s -> Optional.empty();
            case Block.Unknown u -> Optional.empty();
        };
    }

    private static Optional<Candidate> of(ElementRef ref, String kind, List<RichText> texts, boolean replaceable) {
        boolean formula = texts.stream().flatMap(t -> t.spans().stream()).anyMatch(s -> s instanceof Span.InlineMath);
        String text = texts.stream().map(RichText::plain).filter(s -> !s.isBlank()).collect(Collectors.joining(" "));
        return text.isBlank() ? Optional.empty() : Optional.of(new Candidate(ref, kind, text, formula, replaceable));
    }
}
