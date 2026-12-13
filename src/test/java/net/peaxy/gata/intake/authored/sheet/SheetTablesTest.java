package net.peaxy.gata.intake.authored.sheet;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The header rule, on hand-built sheets; cell kinds are inferred as for CSV. */
class SheetTablesTest {

    /** One row; kinds as {@link CsvCells} infers them, so "2" is a number and "A-100" text. */
    static List<SheetCell> row(String... cells) {
        return Arrays.stream(cells).map(CsvCells::of).toList();
    }

    @SafeVarargs
    static SheetGrid sheet(List<SheetCell>... rows) {
        return new SheetGrid("Parts", List.of(rows));
    }

    @Test
    void titleRowsAboveTheHeaderBecomeTheCaption() {
        SheetTables.Outcome o = SheetTables.read(sheet(
                row("Pump P-101 Parts List"),
                row(),
                row("Part", "Description", "Qty"),
                row("A-100", "Seal, inner", "2"),
                row("A-101", "Seal, outer", "1")));

        assertThat(o).isInstanceOfSatisfying(SheetTables.Table.class, t -> {
            assertThat(t.titles()).containsExactly("Pump P-101 Parts List");
            assertThat(t.header()).containsExactly("Part", "Description", "Qty");
            assertThat(t.rows()).containsExactly(List.of("A-100", "Seal, inner", "2"), List.of("A-101", "Seal, outer", "1"));
            assertThat(t.headerRowNo()).isEqualTo(3);
            assertThat(t.untyped()).isFalse();
        });
    }

    @Test
    void aGroupHeadingOverLabelsMakesOneHeaderRow() {
        SheetTables.Outcome o = SheetTables.read(sheet(
                row("Size", "Torque", ""),
                row("", "in-lb", "N·m"),
                row("M6", "80", "9"),
                row("M8", "190", "21")));

        assertThat(o).isInstanceOfSatisfying(SheetTables.Table.class, t -> {
            assertThat(t.header()).containsExactly("Size", "Torque / in-lb", "Torque / N·m");
            assertThat(t.rows()).hasSize(2);
            assertThat(t.headerRowNo()).isEqualTo(2);
        });
    }

    @Test
    void anExportedIndexColumnIsDropped() {
        SheetTables.Outcome o = SheetTables.read(sheet(
                row("", "Part", "Qty"),
                row("0", "A-100", "2"),
                row("1", "A-101", "1")));

        assertThat(o).isInstanceOfSatisfying(SheetTables.Table.class, t -> {
            assertThat(t.header()).containsExactly("Part", "Qty");
            assertThat(t.rows()).containsExactly(List.of("A-100", "2"), List.of("A-101", "1"));
        });
    }

    @Test
    void aRowOfNumbersIsNotAHeader() {
        SheetTables.Outcome o = SheetTables.read(sheet(row("1", "2.5", "3"), row("4", "5.5", "6")));

        assertThat(o).isInstanceOfSatisfying(SheetTables.Rejected.class, r -> assertThat(r.reason())
                .contains("row 1 looks like data").contains("A1 (1) is a number"));
    }

    @Test
    void yearHeadingsStoredAsNumbersAreRejected() {
        // The known false rejection: the message names the cells, so the author can store the years as text.
        SheetTables.Outcome o = SheetTables.read(sheet(row("Item", "2024", "2025"), row("Pumps", "12", "14")));

        assertThat(o).isInstanceOfSatisfying(SheetTables.Rejected.class, r -> assertThat(r.reason())
                .contains("B1 (2024)").contains("C1 (2025)"));
    }

    @Test
    void allTextColumnsAreAcceptedUnchecked() {
        SheetTables.Outcome o = SheetTables.read(sheet(row("Name", "Role"), row("Kyle", "Developer")));

        assertThat(o).isInstanceOfSatisfying(SheetTables.Table.class, t -> assertThat(t.untyped()).isTrue());
    }

    @Test
    void aColumnWithValuesNeedsAHeading() {
        SheetTables.Outcome o = SheetTables.read(sheet(row("Part", "", "Qty"), row("A-100", "Seal", "2")));

        assertThat(o).isInstanceOfSatisfying(SheetTables.Rejected.class, r -> assertThat(r.reason())
                .isEqualTo("column B holds values but has no heading in row 1"));
    }

    @Test
    void aHeaderWithoutDataIsRejected() {
        assertThat(SheetTables.read(sheet(row("Part", "Qty"))))
                .isEqualTo(new SheetTables.Rejected("row 1 has no data under it"));
        assertThat(SheetTables.read(sheet())).isEqualTo(new SheetTables.Rejected("the sheet is empty"));
    }

    @Test
    void aColumnOfSentencesIsANotesSheet() {
        String a = "Replace the seals every 500 hours of operation, or sooner when the pump leaks.";
        String b = "Use only the seal kit listed on the Parts sheet; other kits do not fit the housing.";

        assertThat(SheetTables.read(sheet(row(a), row(), row(b)))).isEqualTo(new SheetTables.Prose(List.of(a, b)));
    }

    @Test
    void columnLettersAreExcels() {
        assertThat(SheetTables.letter(0)).isEqualTo("A");
        assertThat(SheetTables.letter(25)).isEqualTo("Z");
        assertThat(SheetTables.letter(26)).isEqualTo("AA");
        assertThat(SheetTables.letter(701)).isEqualTo("ZZ");
        assertThat(SheetTables.letter(702)).isEqualTo("AAA");
    }
}
