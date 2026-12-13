package net.peaxy.gata.intake.mineru.content;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Lists, tables, and code as MinerU 4.4.5 writes them in structured_content.json. */
class MarkdownBlocksTest {

    private static List<String> plain(List<RichText> items) {
        return items.stream().map(RichText::plain).toList();
    }

    @Test
    void listItemsKeepTheirMarkersAndNestedOnesAreFlattened() {
        assertEquals(List.of("1. Shut down the APU.", "2. Remove the cover."),
                plain(MarkdownBlocks.listItems("1. Shut down the APU.\n2. Remove the cover.")));
        assertEquals(List.of("- Item with bold", "- Child item", "- Second"),
                plain(MarkdownBlocks.listItems("- Item with **bold**\n    - Child item\n- Second")));
        assertEquals(List.of("- Gear pump", "- Rated 3000 psi"),
                plain(MarkdownBlocks.listItems("* Gear pump\n+ Rated 3000 psi")));
    }

    @Test
    void aLineWithoutAMarkerContinuesTheItemAbove() {
        assertEquals(List.of("3. Remove the four bolts and lift the reservoir off.", "4. Cap the lines."),
                plain(MarkdownBlocks.listItems("3. Remove the four bolts\n   and lift the reservoir off.\n4) Cap the lines.")));
    }

    @Test
    void aPipeTableBecomesHtmlWithItsHeaderRow() {
        String html = MarkdownBlocks.tableHtml("| Parameter | Value | Unit |\n| --- | --- | --- |\n| Rated pressure | 3000 | psi |");
        assertEquals("<table><tr><th>Parameter</th><th>Value</th><th>Unit</th></tr>"
                + "<tr><td>Rated pressure</td><td>3000</td><td>psi</td></tr></table>", html);
        assertEquals("simple_table", MarkdownBlocks.tableType(html));
    }

    @Test
    void inACellOnlyThePipeIsEscaped() {
        // MinerU escapes | in a cell and nothing else: x*y stays x*y, and & < > are escaped for HTML.
        assertEquals("<table><tr><th>A|B</th><th>C</th></tr><tr><td>1</td><td>x*y &amp; z&lt;2</td></tr></table>",
                MarkdownBlocks.tableHtml("| A\\|B | C |\n| --- | --- |\n| 1 | x*y & z<2 |"));
        assertEquals("<table><tr><th>Step</th></tr><tr><td>Drain<br>Refill</td></tr></table>",
                MarkdownBlocks.tableHtml("| Step |\n|:---:|\n| Drain<br>Refill |"));
    }

    @Test
    void anHtmlTablePassesThroughAndAPictureHasNone() {
        String merged = "<table><tr><td rowspan=\"2\"><p>Fitting</p></td><td colspan=\"2\"><p>Torque (N·m)</p></td></tr>"
                + "<tr><td><p>Min</p></td><td><p>Max</p></td></tr></table>";
        assertEquals(merged, MarkdownBlocks.tableHtml(merged));
        assertEquals("complex_table", MarkdownBlocks.tableType(merged));
        assertEquals("", MarkdownBlocks.tableHtml("![](images/page_3_table_1.jpg)"));
        assertEquals("", MarkdownBlocks.tableHtml(""));
    }

    @Test
    void codeFencesAndFormulaDelimitersAreRemoved() {
        assertEquals("pumpctl test\npumpctl reset", MarkdownBlocks.codeBody("```bash\npumpctl test\npumpctl reset\n```"));
        assertEquals("bash", MarkdownBlocks.codeLanguage("```bash\npumpctl test\n```"));
        assertNull(MarkdownBlocks.codeLanguage("```\nx\n```"));
        assertEquals("SYMPTOM   CAUSE", MarkdownBlocks.codeBody("SYMPTOM   CAUSE"));
        assertEquals("E = mc^2", MarkdownBlocks.displayMath("$$\nE = mc^2\n$$"));
        assertEquals("E = mc^2", MarkdownBlocks.displayMath("\\[E = mc^2\\]"));
    }
}
