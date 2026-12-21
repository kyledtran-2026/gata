package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Page furniture as MinerU read the Peterbilt Trucks conventional operators manual: a chapter thumb
 * tab at the left edge, the page number at the bottom, and the revision date "( 0 3/ 1 7 )" beside
 * it, all three filed as page numbers on some pages. Boxes are MinerU's, scaled to 0..1000.
 */
class PageLabelsFurnitureTest {

    private static final BBox TAB = new BBox(32, 482, 49, 515);
    private static final BBox PAGE_NUMBER_LEFT = new BBox(71, 919, 100, 945);
    private static final BBox PAGE_NUMBER_RIGHT = new BBox(900, 919, 929, 945);
    private static final BBox DATE = new BBox(889, 923, 929, 947);

    private static Block number(int page, int index, BBox box, String text) {
        return new Block.PageFurniture(new ElementRef(page, index, box), Block.FurnitureKind.PAGE_NUMBER, RichText.of(text));
    }

    private static Block footer(int page, int index, String text) {
        return new Block.PageFurniture(new ElementRef(page, index, new BBox(454, 923, 532, 945)), Block.FurnitureKind.FOOTER,
                RichText.of(text));
    }

    @Test
    void theThumbTabIsNotALabel() {
        ContentList list = new ContentList(List.of(
                new ContentList.Page(163, List.of(number(163, 1, TAB, "4"), number(163, 2, PAGE_NUMBER_LEFT, "4-6"))),
                new ContentList.Page(164, List.of(number(164, 3, TAB, "4")))));

        Map<Integer, String> labels = PageLabels.extract(list);

        assertThat(labels).containsEntry(163, "4-6").doesNotContainKey(164);
    }

    @Test
    void aRevisionDateFiledAsAPageNumberIsNotALabel() {
        // The date sits lower (y0 923) than the page number (919), so it used to win as the lowest block.
        ContentList list = new ContentList(List.of(new ContentList.Page(150, List.of(
                number(150, 1, PAGE_NUMBER_RIGHT, "3 -79"), number(150, 2, DATE, "( 0 3/ 1 7 )")))));

        assertThat(PageLabels.extract(list)).containsEntry(150, "3-79");
    }

    @Test
    void spacesInsideALabelAreRemoved() {
        assertThat(PageLabels.normalize("3 -4 1")).isEqualTo("3-41");
        assertThat(PageLabels.normalize("1 - 1 7")).isEqualTo("1-17");
        assertThat(PageLabels.normalize("i v")).isEqualTo("iv");
        assertThat(PageLabels.normalize("Page 57 of 106")).isEqualTo("57");
        // Not a label once joined: left as read, so nothing is invented.
        assertThat(PageLabels.normalize("Y53-6076- 1 B 1")).isEqualTo("Y53-6076- 1 B 1");
    }

    @Test
    void aFooterWithTheDocumentIdOrTheDateIsNoFallback() {
        ContentList list = new ContentList(List.of(new ContentList.Page(10, List.of(
                footer(10, 1, "Y53-6076- 1 B 1"), footer(10, 2, "( 0 3/ 1 7 )")))));

        assertThat(PageLabels.extract(list)).isEmpty();
    }

    @Test
    void aPageWhoseOnlyNumberWasTheTabIsFilledFromItsNeighbours() {
        List<ContentList.Page> pages = new ArrayList<>();
        for (int idx = 160; idx <= 166; idx++) {
            List<Block> blocks = new ArrayList<>();
            blocks.add(number(idx, idx * 10, TAB, "4"));
            if (idx != 163) {
                blocks.add(number(idx, idx * 10 + 1, PAGE_NUMBER_LEFT, "4-" + (idx - 157)));
            }
            pages.add(new ContentList.Page(idx, blocks));
        }

        Map<Integer, String> labels = PageLabels.extract(new ContentList(pages));

        assertThat(labels).containsEntry(162, "4-5").containsEntry(163, "4-6").containsEntry(164, "4-7");
    }

    @Test
    void tabsAreFoundByPositionOnly() {
        assertThat(PageLabels.isThumbTab(TAB)).isTrue();
        assertThat(PageLabels.isThumbTab(new BBox(951, 400, 975, 440))).as("right edge").isTrue();
        assertThat(PageLabels.isThumbTab(PAGE_NUMBER_LEFT)).as("bottom margin").isFalse();
        assertThat(PageLabels.isThumbTab(new BBox(32, 20, 49, 50))).as("top margin").isFalse();
        assertThat(PageLabels.isThumbTab(BBox.NONE)).isFalse();
        assertThat(PageLabels.isRevisionDate("( 0 3/ 1 7 )")).isTrue();
        assertThat(PageLabels.isRevisionDate("03/2017")).isTrue();
        assertThat(PageLabels.isRevisionDate("3-17")).isFalse();
    }
}
