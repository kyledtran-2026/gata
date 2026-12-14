package net.peaxy.gata.intake.authored.sheet;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CsvGridTest {

    private static List<String> texts(List<SheetCell> row) {
        return row.stream().map(SheetCell::text).toList();
    }

    @Test
    void commaSeparatedWithQuotesAndALineBreakInAField() {
        SheetGrid g = CsvGrid.read("""
                Part,Description,Qty
                A-100,"Seal, inner",2
                A-101,"Seal,
                outer",1
                """, null, 1_000);

        assertThat(g.name()).isNull();
        assertThat(g.rows()).hasSize(3);
        assertThat(texts(g.rows().get(1))).containsExactly("A-100", "Seal, inner", "2");
        assertThat(texts(g.rows().get(2))).containsExactly("A-101", "Seal,\nouter", "1");
        assertThat(g.rows().get(1).get(2).kind()).isEqualTo(SheetCell.Kind.NUMBER);
    }

    @Test
    void semicolonsWithDecimalCommasAreFound() {
        assertThat(CsvGrid.sniff("Part;Qty;Weight\nA-100;2;1,5\nA-101;3;2,25\n")).isEqualTo(';');
        assertThat(CsvGrid.sniff("Part,Qty\nA-100,2\n")).isEqualTo(',');
        assertThat(CsvGrid.sniff("Part\tQty\nA-100\t2\n")).isEqualTo('\t');
        assertThat(CsvGrid.sniff("Part\nA-100\n")).isEqualTo(','); // one column: any delimiter will do
    }

    @Test
    void anExcelSepLineDecidesAndIsNotARow() {
        SheetGrid g = CsvGrid.read("sep=|\nPart|Qty\nA-100|2\n", null, 1_000);

        assertThat(texts(g.rows().getFirst())).containsExactly("Part", "Qty");
        assertThat(g.rows()).hasSize(2);
    }

    @Test
    void tsvIsSplitOnTabs() {
        SheetGrid g = CsvGrid.read("Part\tNote\nA-100\tSeal, inner; spare\n", '\t', 1_000);

        assertThat(texts(g.rows().get(1))).containsExactly("A-100", "Seal, inner; spare");
    }

    @Test
    void tooManyCellsFail() {
        assertThatThrownBy(() -> CsvGrid.read("a,b\nc,d\ne,f\n", null, 5))
                .isInstanceOf(SheetException.TooLarge.class)
                .hasMessageContaining("gata.authored.max-cells");
    }

    @Test
    void brokenQuotingIsUnreadable() {
        assertThatThrownBy(() -> CsvGrid.read("Part,Note\nA-100,\"Seal\" inner,2\n", ',', 1_000))
                .isInstanceOf(SheetException.Unreadable.class);
    }
}
