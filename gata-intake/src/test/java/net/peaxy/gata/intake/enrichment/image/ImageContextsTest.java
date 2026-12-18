package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.intake.enrichment.image.ImageContexts;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The context step 300 sends with an image, read from content-list blocks. */
class ImageContextsTest {

    private static ElementRef ref(int i) {
        return new ElementRef(0, i, BBox.NONE);
    }

    private static final List<Block> WORD = List.of(
            new Block.Title(ref(0), RichText.of("HP-200 Hydraulic Pump"), 2),
            new Block.Paragraph(ref(1), RichText.of("The HP-200 is a gear pump.")),
            new Block.Title(ref(2), RichText.of("2 Installation"), 3),
            new Block.Title(ref(3), RichText.of("2.1 Mounting"), 4),
            new Block.Paragraph(ref(4), RichText.of("Torque the nuts.")),
            new Block.Image(ref(5), "images/page_0_image_8.jpg", RichText.of("Figure 1 HP-200 pump"), RichText.EMPTY),
            new Block.PageFurniture(ref(6), Block.FurnitureKind.FOOTER, RichText.of("6-11")),
            new Block.Title(ref(7), RichText.of("3 Troubleshooting"), 3),
            new Block.Paragraph(ref(8), RichText.of("Low pressure means worn gears.")));

    @Test
    void sectionPathsFollowHeadingLevels() {
        List<String> paths = ImageContexts.sectionPaths(WORD);
        assertEquals("HP-200 Hydraulic Pump > 2 Installation > 2.1 Mounting", paths.get(5));
        assertEquals("HP-200 Hydraulic Pump > 3 Troubleshooting", paths.get(8)); // a level-3 heading closes 2.1
        assertEquals("HP-200 Hydraulic Pump", paths.get(1));
    }

    @Test
    void nothingBeforeTheFirstHeading() {
        List<Block> blocks = List.of(new Block.Paragraph(ref(0), RichText.of("Intro")),
                new Block.Title(ref(1), RichText.of("Scope"), 2));
        assertEquals(Arrays.asList(null, "Scope"), ImageContexts.sectionPaths(blocks));
    }

    @Test
    void nearbyTextIsClosestFirstAndSkipsPageFurniture() {
        assertEquals("Torque the nuts.\n3 Troubleshooting", ImageContexts.nearbyText(WORD, 5, 10));
        assertEquals("HP-200 Hydraulic Pump\nThe HP-200 is a gear pump.\n2 Installation\n2.1 Mounting\nTorque the nuts.\n"
                + "3 Troubleshooting\nLow pressure means worn gears.", ImageContexts.nearbyText(WORD, 5, 1000));
        assertNull(ImageContexts.nearbyText(List.of(new Block.Image(ref(0), "a.jpg", RichText.EMPTY, RichText.EMPTY)), 0, 100));
    }

    @Test
    void aBlockWithoutABoxHasNone() {
        assertNull(ImageContexts.bbox(BBox.NONE));
        assertEquals(List.of(118.0, 71.0, 434.0, 95.0), ImageContexts.bbox(new BBox(118, 71, 434, 95)));
        assertNull(ImageContexts.text(RichText.EMPTY));
    }
}
