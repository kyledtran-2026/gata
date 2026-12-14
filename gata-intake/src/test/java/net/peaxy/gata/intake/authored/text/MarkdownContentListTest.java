package net.peaxy.gata.intake.authored.text;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.authored.Blocks.caption;
import static net.peaxy.gata.intake.authored.Blocks.html;
import static net.peaxy.gata.intake.authored.Blocks.items;
import static net.peaxy.gata.intake.authored.Blocks.language;
import static net.peaxy.gata.intake.authored.Blocks.level;
import static net.peaxy.gata.intake.authored.Blocks.text;
import static net.peaxy.gata.intake.authored.Blocks.types;
import static org.assertj.core.api.Assertions.assertThat;

class MarkdownContentListTest {

    private static List<Map<String, Object>> blocks(String markdown) {
        return MarkdownContentList.blocks(markdown);
    }

    @Test
    void headingsKeepTheAuthorsLevel() {
        List<Map<String, Object>> b = blocks("""
                # Pump P-101

                ## Installation

                Mount the pump.

                ### Wiring

                Setext heading
                --------------
                """);

        assertThat(types(b)).containsExactly("title", "title", "paragraph", "title", "title");
        assertThat(b.stream().filter(x -> x.get("type").equals("title")).map(x -> text(x) + "/" + level(x)))
                .containsExactly("Pump P-101/1", "Installation/2", "Wiring/3", "Setext heading/2");
    }

    @Test
    void inlineMarkupIsDroppedAndUrlsLeftOut() {
        List<Map<String, Object>> b = blocks("""
                See the **[service manual](https://example.com/svc.pdf)** and run `mvn install`
                before *starting*.
                """);

        assertThat(text(b.getFirst())).isEqualTo("See the service manual and run `mvn install` before starting.");
    }

    @Test
    void aParagraphOfImagesOnlyIsDropped() {
        List<Map<String, Object>> b = blocks("""
                ![Pump cutaway](img/cutaway.png)
                ![Wiring](img/wiring.png)

                The ![valve](v.png) valve opens.
                """);

        assertThat(b).hasSize(1);
        assertThat(text(b.getFirst())).isEqualTo("The valve valve opens.");
    }

    @Test
    void listsAreFlattenedWithNumbersKept() {
        List<Map<String, Object>> b = blocks("""
                3. Remove the cover.
                4. Replace the seals:
                   - inner seal
                   - outer seal
                5. Run:

                   ```
                   pumpctl test
                   ```
                """);

        assertThat(items(b.getFirst())).containsExactly(
                "3. Remove the cover.", "4. Replace the seals:", "  inner seal", "  outer seal",
                "5. Run: pumpctl test");
    }

    @Test
    void codeBlocksKeepTheirLanguage() {
        List<Map<String, Object>> b = blocks("""
                ```yaml title="config"
                port: 8080
                ```

                    indented code
                """);

        assertThat(types(b)).containsExactly("code", "code");
        assertThat(language(b.get(0))).isEqualTo("yaml");
        assertThat(text(b.get(0))).isEqualTo("port: 8080");
        assertThat(language(b.get(1))).isNull();
        assertThat(text(b.get(1))).isEqualTo("indented code");
    }

    @Test
    void gfmTablesBecomeHtmlTables() {
        List<Map<String, Object>> b = blocks("""
                Table 3 Seal kit

                | Part number | Description | Qty |
                |---|---|--:|
                | A-100 | Seal, **inner** | 2 |
                | A-101 | Seal & ring <b> | 1 |
                """);

        assertThat(types(b)).containsExactly("paragraph", "table");
        String html = html(b.get(1));
        assertThat(html).startsWith("<table>").contains("<th>Part number</th>", "<td>A-100</td>");
        assertThat(html).contains("Seal &amp; ring"); // escaped, and decoded again by HtmlTable
        assertThat(caption(b.get(1))).isEmpty(); // the line above is a caption only if StructureBuilder says so
    }

    @Test
    void anHtmlTableIsPassedOnAndOtherHtmlDropped() {
        List<Map<String, Object>> b = blocks("""
                <table><tr><th>Code</th><th>Meaning</th></tr><tr><td>E1</td><td>Low pressure</td></tr></table>

                <div align="center">centered</div>
                """);

        assertThat(types(b)).containsExactly("table");
        assertThat(html(b.getFirst())).contains("<td>E1</td>");
    }

    @Test
    void alertsBecomeAdmonitionText() {
        List<Map<String, Object>> b = blocks("""
                > [!WARNING]
                > Hot surface. Let the pump cool.

                > **CAUTION:** Sharp edges.

                > A plain quote.
                """);

        assertThat(b.stream().map(x -> text(x))).containsExactly(
                "WARNING: Hot surface. Let the pump cool.", "CAUTION: Sharp edges.", "A plain quote.");
    }

    @Test
    void frontMatterTitleOpensTheDocument() {
        List<Map<String, Object>> b = blocks("""
                ---
                title: "Pump P-101 Service Guide"
                version: 3
                ---

                ## Installation
                """);

        assertThat(types(b)).containsExactly("title", "title");
        assertThat(text(b.getFirst())).isEqualTo("Pump P-101 Service Guide");
        assertThat(level(b.getFirst())).isEqualTo(1);
    }

    @Test
    void aLevelOneHeadingWinsOverFrontMatter() {
        List<Map<String, Object>> b = blocks("""
                ---
                title: Service Guide
                ---

                # Pump P-101
                """);

        assertThat(b).singleElement().satisfies(x -> assertThat(text(x)).isEqualTo("Pump P-101"));
    }

    @Test
    void breaksAndEmptyFilesGiveNothing() {
        assertThat(blocks("---\n\n***\n")).isEmpty();
        assertThat(blocks("")).isEmpty();
        assertThat(blocks("   \n\n")).isEmpty();
    }
}
