package net.peaxy.gata.intake.extraction.table;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A table without pages (an authored file) has no "Page:" line in its row chunks. */
class TableRowSerializerPagesTest {

    private static final List<NormalizedTable.Row> ROWS = List.of(new NormalizedTable.Row(1, List.of("A-100", "2"), null));

    private static String text(List<String> pages) {
        TableRowSerializer.Input input = new TableRowSerializer.Input("Pump parts", "Parts", pages,
                List.of("PART NUMBER", "QTY"), ROWS, null);
        return TableRowSerializer.serialize(input, 1000).getFirst().text();
    }

    @Test
    void pagesAreNamedWhenKnown() {
        assertThat(text(List.of("2-14"))).contains("Page: 2-14");
    }

    @Test
    void noPagesNoPageLine() {
        assertThat(text(List.of())).doesNotContain("Page");
        assertThat(text(List.of(""))).doesNotContain("Page"); // blank labels are dropped, not printed
        assertThat(text(List.of())).contains("PART NUMBER: A-100 | QTY: 2");
    }
}
