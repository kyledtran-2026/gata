package net.peaxy.gata.intake.authored.sheet;

import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Workbooks are built here with POI, so the fixtures are readable code rather than binary files. */
class WorkbookGridsTest {

    @TempDir
    Path dir;

    private Path workbook(Consumer<Workbook> build) throws IOException {
        Path file = dir.resolve("test.xlsx");
        try (Workbook wb = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            build.accept(wb);
            wb.write(out);
        }
        return file;
    }

    private static List<String> texts(List<SheetCell> row) {
        return row.stream().map(SheetCell::text).toList();
    }

    @Test
    void valuesReadAsExcelShowsThem() throws IOException {
        Path file = workbook(wb -> {
            Sheet s = wb.createSheet("Parts");
            CellStyle zeros = wb.createCellStyle();
            zeros.setDataFormat(wb.createDataFormat().getFormat("00000"));
            CellStyle date = wb.createCellStyle();
            date.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd"));

            Row h = s.createRow(0);
            h.createCell(0).setCellValue("Part");
            h.createCell(1).setCellValue("Qty");
            h.createCell(2).setCellValue("Total");
            h.createCell(3).setCellValue("Received");
            Row r = s.createRow(1);
            r.createCell(0).setCellValue(123);
            r.getCell(0).setCellStyle(zeros);
            r.createCell(1).setCellValue(2);
            r.createCell(2).setCellFormula("B2*3");
            r.createCell(3).setCellValue(LocalDate.of(2026, 12, 12));
            r.getCell(3).setCellStyle(date);
            // A formula's stored result is what Excel last computed; POI writes it when told to.
            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
        });

        List<SheetGrid> grids = WorkbookGrids.read(file, 1_000);

        assertThat(grids).singleElement().satisfies(g -> {
            assertThat(g.name()).isEqualTo("Parts");
            List<SheetCell> row = g.rows().get(1);
            assertThat(texts(row)).containsExactly("00123", "2", "6", "2026-12-12");
            assertThat(row.get(0).kind()).isEqualTo(SheetCell.Kind.NUMBER);
            assertThat(row.get(2).kind()).isEqualTo(SheetCell.Kind.NUMBER); // the formula's cached result
            assertThat(row.get(3).kind()).isEqualTo(SheetCell.Kind.DATE);
        });
    }

    @Test
    void hiddenSheetsAreSkipped() throws IOException {
        Path file = workbook(wb -> {
            wb.createSheet("Parts").createRow(0).createCell(0).setCellValue("Part");
            wb.createSheet("Lookup").createRow(0).createCell(0).setCellValue("x");
            wb.setSheetHidden(1, true);
        });

        assertThat(WorkbookGrids.read(file, 1_000)).extracting(SheetGrid::name).containsExactly("Parts");
    }

    @Test
    void aVerticalMergeRepeatsItsValueDown() throws IOException {
        Path file = workbook(wb -> {
            Sheet s = wb.createSheet("Parts");
            Row h = s.createRow(0);
            h.createCell(0).setCellValue("Assembly");
            h.createCell(1).setCellValue("Part");
            s.createRow(1).createCell(0).setCellValue("Pump");
            s.getRow(1).createCell(1).setCellValue("A-100");
            s.createRow(2).createCell(1).setCellValue("A-101");
            s.addMergedRegion(new CellRangeAddress(1, 2, 0, 0));
        });

        SheetGrid g = WorkbookGrids.read(file, 1_000).getFirst();

        assertThat(texts(g.rows().get(2))).containsExactly("Pump", "A-101");
    }

    @Test
    void blankRowsKeepRowNumbersAndTrailingBlanksAreDropped() throws IOException {
        Path file = workbook(wb -> {
            Sheet s = wb.createSheet("Parts");
            s.createRow(2).createCell(0).setCellValue("Part");
            s.getRow(2).createCell(5); // formatted but empty
            s.createRow(10); // an empty physical row at the end
        });

        SheetGrid g = WorkbookGrids.read(file, 1_000).getFirst();

        assertThat(g.rows()).hasSize(3); // rows 1 and 2 empty, row 3 the header
        assertThat(texts(g.rows().get(2))).containsExactly("Part");
    }

    @Test
    void tooManyCellsFail() throws IOException {
        Path file = workbook(wb -> {
            Sheet s = wb.createSheet("Parts");
            for (int r = 0; r < 4; r++) {
                s.createRow(r).createCell(0).setCellValue("x" + r);
            }
        });

        assertThatThrownBy(() -> WorkbookGrids.read(file, 3))
                .isInstanceOf(SheetException.TooLarge.class)
                .hasMessageContaining("Sheet 'Parts'");
    }

    @Test
    void aFileThatIsNotAWorkbookIsUnreadable() throws IOException {
        Path file = dir.resolve("fake.xlsx");
        Files.writeString(file, "Part,Qty\nA-100,2\n");

        assertThatThrownBy(() -> WorkbookGrids.read(file, 1_000)).isInstanceOf(SheetException.Unreadable.class);
    }
}
