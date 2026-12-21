package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.extraction.textlayer.BlockReadings.Counts;
import net.peaxy.gata.intake.extraction.textlayer.BlockReadings.Reading;
import net.peaxy.gata.intake.extraction.textlayer.TextSourceComparison.Verdict;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import net.peaxy.gata.intake.mineru.content.Span;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Which blocks are read and which readings replace MinerU's, on page 4-6 of the Peterbilt Trucks
 * conventional operators manual as MinerU read it. The second reading comes from a map, as PDFBox
 * would give it.
 */
class BlockReadingsTest {

    private static final BBox BOX = new BBox(100, 100, 500, 200);

    private static ElementRef ref(int page, int index) {
        return new ElementRef(page, index, BOX);
    }

    private static Block paragraph(int page, int index, String text) {
        return new Block.Paragraph(ref(page, index), RichText.of(text));
    }

    /** What PDFBox reads per element index. */
    private static final Map<Integer, String> PDFBOX = new HashMap<>(Map.of(
            1, "In cold weather, fast engine starting helps relieve the loads on the electrical system.",
            2, "Cold Weather",
            3, "4-6",
            4, "Engine Block Heater (Option)",
            5, "Torque to 55-76 lb. in.",
            6, "Contents 4-1 Starting and Operating 4-5"));

    private static final ContentList LIST = new ContentList(List.of(
            new ContentList.Page(5, List.of(
                    paragraph(5, 1, "I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the "
                            + "el ectri ca l syste m ."),
                    new Block.Title(ref(5, 2), RichText.of("Cold Weather"), 2),
                    new Block.PageFurniture(ref(5, 3), Block.FurnitureKind.PAGE_NUMBER, RichText.of("4 -6")),
                    new Block.Title(ref(5, 4), RichText.of("E ng i ne B lock Heater ( O pt i o n )"), 2),
                    paragraph(5, 5, "Torque to 5 5 - 7 5 lb . in ."),
                    new Block.IndexBlock(ref(5, 6), List.of(RichText.of("Contents 4 - 1"), RichText.of("Starting and Operating 4 - 5"))),
                    new Block.ListBlock(ref(5, 7), Block.ListKind.TEXT, List.of(RichText.of("K ee p the el ectri ca l"))),
                    new Block.Paragraph(ref(5, 8), new RichText(List.of(new Span.Text("Pressure"), new Span.InlineMath("p_1")))),
                    new Block.Paragraph(new ElementRef(5, 9, BBox.NONE), RichText.of("no box")))),
            new ContentList.Page(6, List.of(paragraph(6, 10, "Next page")))));

    private static Counts read(List<Reading> sink) throws IOException {
        return BlockReadings.read(LIST, (page, boxes) -> {
            Map<Integer, String> out = new HashMap<>();
            boxes.keySet().forEach(i -> out.put(i, PDFBOX.getOrDefault(i, "")));
            return out;
        }, 5, 5, () -> true, sink::add);
    }

    @Test
    void sameLettersWithFewerFragmentsReplace() throws IOException {
        List<Reading> readings = new ArrayList<>();
        read(readings);
        Map<Integer, Reading> byIndex = new HashMap<>();
        readings.forEach(r -> byIndex.put(r.elementIndex(), r));

        assertThat(byIndex.get(1).verdict()).isEqualTo(Verdict.SPACING);
        assertThat(byIndex.get(1).replace()).isTrue();
        assertThat(byIndex.get(1).mineruSpaced()).isTrue();
        assertThat(byIndex.get(1).secondSpaced()).isFalse();
        // Page labels and titles are replaced too: "4 -6" and "4-6" have the same letters.
        assertThat(byIndex.get(3).replace()).isTrue();
        assertThat(byIndex.get(4).replace()).isTrue();
    }

    @Test
    void aSameTextIsNotReplacedAndOtherLettersNever() throws IOException {
        List<Reading> readings = new ArrayList<>();
        read(readings);
        Map<Integer, Reading> byIndex = new HashMap<>();
        readings.forEach(r -> byIndex.put(r.elementIndex(), r));

        assertThat(byIndex.get(2).verdict()).isEqualTo(Verdict.SAME);
        assertThat(byIndex.get(2).replace()).isFalse();
        // 55-75 against 55-76: a value would change, so MinerU's text stays.
        assertThat(byIndex.get(5).verdict()).isEqualTo(Verdict.DIFFERENT);
        assertThat(byIndex.get(5).replace()).isFalse();
    }

    @Test
    void indexBlocksAreComparedButNotReplaced() throws IOException {
        List<Reading> readings = new ArrayList<>();
        read(readings);
        Reading index = readings.stream().filter(r -> r.elementIndex() == 6).findFirst().orElseThrow();

        assertThat(index.verdict()).isEqualTo(Verdict.SPACING);
        assertThat(index.replace()).as("one text cannot give back one entry per printed line").isFalse();
    }

    @Test
    void listsFormulasAndBlocksWithoutABoxAreNotRead() throws IOException {
        List<Reading> readings = new ArrayList<>();
        Counts counts = read(readings);

        assertThat(readings).extracting(Reading::elementIndex).containsExactly(1, 2, 3, 4, 5, 6);
        assertThat(counts.blocks()).isEqualTo(6);
        assertThat(counts.withFormulas()).isEqualTo(1);
        assertThat(counts.withoutBox()).isEqualTo(1);
        assertThat(counts.replaced()).isEqualTo(3);
        assertThat(counts.verdicts()).containsEntry(Verdict.SPACING, 4).containsEntry(Verdict.SAME, 1)
                .containsEntry(Verdict.DIFFERENT, 1).containsEntry(Verdict.EMPTY, 0);
    }

    @Test
    void onlyThePagesAskedForAreRead() throws IOException {
        List<Reading> readings = new ArrayList<>();
        read(readings);
        assertThat(readings).noneMatch(r -> r.pageIdx() == 6);
    }

    @Test
    void aSecondReadingWithMoreFragmentsKeepsMineru() {
        BlockReadings.Candidate c = new BlockReadings.Candidate(ref(0, 1), "paragraph", "Keep the electrical system", false, true);
        Reading r = BlockReadings.reading(c, "K eep the el ectrical s ystem");

        assertThat(r.verdict()).isEqualTo(Verdict.SPACING);
        assertThat(r.replace()).isFalse();
    }

    @Test
    void aLostLeaseStopsTheReading() {
        assertThatThrownBy(() -> BlockReadings.read(LIST, (page, boxes) -> Map.of(), 0, 10, () -> false, r -> {
        })).isInstanceOf(CancellationException.class);
    }
}
