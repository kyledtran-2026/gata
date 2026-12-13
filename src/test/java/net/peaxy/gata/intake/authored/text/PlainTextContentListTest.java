package net.peaxy.gata.intake.authored.text;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.authored.Blocks.items;
import static net.peaxy.gata.intake.authored.Blocks.text;
import static net.peaxy.gata.intake.authored.Blocks.types;
import static org.assertj.core.api.Assertions.assertThat;

class PlainTextContentListTest {

    private static List<Map<String, Object>> blocks(String text) {
        return PlainTextContentList.blocks(text);
    }

    @Test
    void wrappedLinesJoinAndBrokenWordsMend() {
        List<Map<String, Object>> b = blocks("""
                Perform this mainte-
                nance every 500 hours of
                operation.

                Second paragraph, with a dash-
                Separated word kept.
                """);

        assertThat(b.stream().map(x -> text(x))).containsExactly(
                "Perform this maintenance every 500 hours of operation.",
                "Second paragraph, with a dash- Separated word kept.");
    }

    @Test
    void ruleLinesAndPageBreaksEndParagraphs() {
        List<Map<String, Object>> b = blocks("INSTALLATION\n============\nMount the pump.\fPage two text.\n-----\nEnd.");

        assertThat(b.stream().map(x -> text(x)))
                .containsExactly("INSTALLATION", "Mount the pump.", "Page two text.", "End.");
    }

    @Test
    void aLeadInStaysAParagraphBeforeItsList() {
        List<Map<String, Object>> b = blocks("""
                Do the following:
                - Close valve V-1.
                - Open drain D-2 slowly
                  until the line is empty.
                1. Check the gauge.
                2. Record the reading.
                """);

        assertThat(types(b)).containsExactly("paragraph", "list");
        assertThat(text(b.get(0))).isEqualTo("Do the following:");
        assertThat(items(b.get(1))).containsExactly("Close valve V-1.",
                "Open drain D-2 slowly until the line is empty.", "1. Check the gauge.", "2. Record the reading.");
    }

    @Test
    void aLoneNumberedLineIsLeftToTheProfile() {
        List<Map<String, Object>> b = blocks("""
                1. SCOPE

                This standard covers pumps.
                """);

        assertThat(types(b)).containsExactly("paragraph", "paragraph");
        assertThat(text(b.getFirst())).isEqualTo("1. SCOPE");
    }

    @Test
    void columnAlignedTextStaysPreformatted() {
        String table = """
                PART      DESCRIPTION        QTY
                A-100     Seal, inner        2
                A-101     Seal, outer        1""";

        List<Map<String, Object>> b = blocks(table + "\n\nAfter the table.\n");

        assertThat(types(b)).containsExactly("code", "paragraph");
        assertThat(text(b.getFirst())).isEqualTo(table);
    }

    @Test
    void blankInputGivesNothing() {
        assertThat(blocks("")).isEmpty();
        assertThat(blocks("\n \n\t\n")).isEmpty();
    }
}
