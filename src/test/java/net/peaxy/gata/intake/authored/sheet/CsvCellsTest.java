package net.peaxy.gata.intake.authored.sheet;

import org.junit.jupiter.api.Test;

import static net.peaxy.gata.intake.authored.sheet.SheetCell.Kind.BLANK;
import static net.peaxy.gata.intake.authored.sheet.SheetCell.Kind.BOOLEAN;
import static net.peaxy.gata.intake.authored.sheet.SheetCell.Kind.DATE;
import static net.peaxy.gata.intake.authored.sheet.SheetCell.Kind.NUMBER;
import static net.peaxy.gata.intake.authored.sheet.SheetCell.Kind.TEXT;
import static org.assertj.core.api.Assertions.assertThat;

class CsvCellsTest {

    @Test
    void numbers() {
        for (String n : new String[]{"2", "-12", "1,234.50", "$5", "€ 1,000", "12.5%", ".5", "+3.0"}) {
            assertThat(CsvCells.of(n).kind()).as(n).isEqualTo(NUMBER);
        }
    }

    @Test
    void identifiersWithALeadingZeroStayText() {
        assertThat(CsvCells.of("00123").kind()).isEqualTo(TEXT);
        assertThat(CsvCells.of("0451-A").kind()).isEqualTo(TEXT);
        assertThat(CsvCells.of("0.5").kind()).isEqualTo(NUMBER);
        assertThat(CsvCells.of("0").kind()).isEqualTo(NUMBER);
    }

    @Test
    void datesBooleansTextAndBlanks() {
        assertThat(CsvCells.of("2026-12-12").kind()).isEqualTo(DATE);
        assertThat(CsvCells.of("2026-12-12 14:30").kind()).isEqualTo(DATE);
        assertThat(CsvCells.of("12/12/2026").kind()).isEqualTo(DATE);
        assertThat(CsvCells.of("TRUE").kind()).isEqualTo(BOOLEAN);
        assertThat(CsvCells.of("A-100").kind()).isEqualTo(TEXT);
        assertThat(CsvCells.of("$").kind()).isEqualTo(TEXT);
        assertThat(CsvCells.of("  ").kind()).isEqualTo(BLANK);
        assertThat(CsvCells.of("  Seal  ").text()).isEqualTo("Seal");
    }
}
