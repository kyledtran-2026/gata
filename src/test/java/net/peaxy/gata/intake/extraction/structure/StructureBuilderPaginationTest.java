package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListReader;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which documents carry page labels. The blocks are shaped as MinerU 4.4.5 renders them: a PDF's
 * with boxes, a Word file's on one page without boxes, a deck's one page per slide without boxes.
 */
class StructureBuilderPaginationTest {

    private static Map<String, Object> paragraph(String text, List<Integer> bbox) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "paragraph");
        block.put("content", Map.of("paragraph_content", List.of(Map.of("type", "text", "content", text))));
        if (bbox != null) {
            block.put("bbox", bbox);
        }
        return block;
    }

    private static ContentList mineru(List<List<Map<String, Object>>> pages) {
        return ContentListReader.fromTree(pages, ContentList.Origin.MINERU);
    }

    @Test
    void aPdfHasPagesEvenWhenItHasOnlyOne() {
        assertTrue(StructureBuilder.paginated(mineru(List.of(
                List.of(paragraph("The HP-200 is a gear pump.", List.of(118, 116, 624, 132)))))));
    }

    @Test
    void aWordOrHtmlFileReadNativelyHasNoPages() {
        assertFalse(StructureBuilder.paginated(mineru(List.of(
                List.of(paragraph("The HP-200 is a gear pump.", null), paragraph("Torque the nuts.", null))))));
    }

    @Test
    void aDeckHasOnePagePerSlide() {
        assertTrue(StructureBuilder.paginated(mineru(List.of(
                List.of(paragraph("HP-200 overview", null)),
                List.of(paragraph("Torque values", null))))));
    }

    @Test
    void anAuthoredFileNeverHasPages() {
        assertFalse(StructureBuilder.paginated(ContentListReader.fromTree(List.of(
                List.of(paragraph("Body", null))), ContentList.Origin.AUTHORED)));
    }
}
