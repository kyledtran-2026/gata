package net.peaxy.gata.intake.authored.sheet;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.authored.Blocks.caption;
import static net.peaxy.gata.intake.authored.Blocks.html;
import static net.peaxy.gata.intake.authored.Blocks.level;
import static net.peaxy.gata.intake.authored.Blocks.text;
import static net.peaxy.gata.intake.authored.Blocks.types;
import static net.peaxy.gata.intake.authored.sheet.SheetTablesTest.row;
import static org.assertj.core.api.Assertions.assertThat;

class SheetContentListTest {

    private static final List<List<SheetCell>> PARTS = List.of(
            row("Part", "Qty"),
            row("A-100", "2"));

    @Test
    void aNamedSheetGetsAHeadingAndCaptionsItsTable() {
        SheetContentList.Result r = SheetContentList.blocks(List.of(new SheetGrid("Pump parts", PARTS)), "pump-list");

        assertThat(types(r.blocks())).containsExactly("title", "table");
        assertThat(text(r.blocks().get(0))).isEqualTo("Pump parts");
        assertThat(level(r.blocks().get(0))).isEqualTo(1);
        assertThat(caption(r.blocks().get(1))).isEqualTo("Pump parts");
        assertThat(html(r.blocks().get(1)))
                .isEqualTo("<table><tr><td>Part</td><td>Qty</td></tr><tr><td>A-100</td><td>2</td></tr></table>");
        assertThat(r.tables()).isEqualTo(1);
    }

    @Test
    void aDefaultSheetNameOrACsvTakesTheFileName() {
        for (String name : new String[]{"Sheet1", null}) {
            SheetContentList.Result r = SheetContentList.blocks(List.of(new SheetGrid(name, PARTS)), "pump-list");

            assertThat(types(r.blocks())).as(String.valueOf(name)).containsExactly("table");
            assertThat(caption(r.blocks().getFirst())).isEqualTo("pump-list");
        }
    }

    @Test
    void titleRowsWinOverTheSheetName() {
        List<List<SheetCell>> rows = List.of(row("Pump P-101"), row("Rev C"), row("Part", "Qty"), row("A-100", "2"));

        SheetContentList.Result r = SheetContentList.blocks(List.of(new SheetGrid("Parts", rows)), "pump-list");

        assertThat(caption(r.blocks().get(1))).isEqualTo("Pump P-101 – Rev C");
    }

    @Test
    void cellTextIsEscaped() {
        List<List<SheetCell>> rows = List.of(row("Part", "Note"), row("A-100", "Seal & ring <b>"));

        String html = html(SheetContentList.blocks(List.of(new SheetGrid(null, rows)), "f").blocks().getFirst());

        assertThat(html).contains("<td>Seal &amp; ring &lt;b&gt;</td>");
    }

    @Test
    void aRejectedSheetIsSkippedAndNamed() {
        SheetContentList.Result r = SheetContentList.blocks(List.of(
                new SheetGrid("Parts", PARTS),
                new SheetGrid("Lookup", List.of(row("1", "2"), row("3", "4")))), "pump-list");

        assertThat(r.tables()).isEqualTo(1);
        assertThat(r.skipped()).containsOnlyKeys("Lookup");
        assertThat(r.skipped().get("Lookup")).contains("row 1 looks like data");
    }

    @Test
    void aNotesSheetBecomesParagraphs() {
        String note = "Replace the seals every 500 hours of operation, or sooner when the pump leaks.";

        SheetContentList.Result r = SheetContentList.blocks(List.of(new SheetGrid("Notes", List.of(row(note)))), "f");

        assertThat(types(r.blocks())).containsExactly("title", "paragraph");
        assertThat(text(r.blocks().get(1))).isEqualTo(note);
        assertThat(r.tables()).isZero();
    }

    @Test
    void untypedSheetsAreReported() {
        SheetContentList.Result r = SheetContentList.blocks(List.of(
                new SheetGrid("Staff", List.of(row("Name", "Role"), row("Kyle", "Developer")))), "f");

        assertThat(r.untyped()).containsExactly("Staff");
        assertThat(r.skipped()).isEqualTo(Map.of());
    }
}
