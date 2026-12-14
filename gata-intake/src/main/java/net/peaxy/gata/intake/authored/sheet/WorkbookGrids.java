package net.peaxy.gata.intake.authored.sheet;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ooxml.POIXMLException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.util.RecordFormatException;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * An xlsx or xls workbook to one sheet grid per visible sheet, through Apache POI.
 *
 * <ul>
 * <li><b>Values as shown.</b> Cells are rendered by {@link DataFormatter}, so a part number
 *     formatted "00000", a date, or "12.5%" reads as Excel shows it, which is what people search
 *     for, not {@code 123.0} or {@code 45658}.</li>
 * <li><b>Formulas are never evaluated.</b> The result Excel stored when the file was last saved is
 *     used: evaluating would fail on external links and change volatile functions.</li>
 * <li><b>Hidden sheets are skipped</b>, because they hold lookups and working space. Hidden rows
 *     and columns are kept: a filter hides real data.</li>
 * <li><b>Merged cells.</b> A vertical merge is one value for every row it covers (a group name over
 *     several part rows), so it is repeated down, as {@code HtmlTable} repeats a rowspan. A
 *     horizontal merge is one wide cell; the cells it covers stay blank, which the header rule reads
 *     as a group heading over the labels below it.</li>
 * <li><b>Size.</b> Blank cells at the end of a row are not kept, so formatting applied to whole
 *     rows costs nothing. More than {@code maxCells} kept cells across the workbook fail it.</li>
 * </ul>
 *
 * <p>The file is opened read-only from disk, where POI reads the zip entries in place, instead of
 * buffering a stream whole. POI's zip-bomb guard (minimum inflate ratio) is on by default.
 */
public final class WorkbookGrids {

    private WorkbookGrids() {
    }

    /**
     * @throws SheetException.TooLarge   past {@code maxCells}
     * @throws SheetException.Protected  for a password-protected workbook
     * @throws SheetException.Unreadable for a file POI cannot read as a workbook
     */
    public static List<SheetGrid> read(Path file, long maxCells) {
        DataFormatter formatter = new DataFormatter(Locale.US);
        formatter.setUseCachedValuesForFormulaCells(true);
        try (Workbook wb = WorkbookFactory.create(file.toFile(), null, true)) {
            List<SheetGrid> out = new ArrayList<>();
            long cells = 0;
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                if (wb.getSheetVisibility(s) != SheetVisibility.VISIBLE) {
                    continue;
                }
                Sheet sheet = wb.getSheetAt(s);
                List<List<SheetCell>> rows = rows(sheet, formatter, maxCells - cells);
                cells += rows.stream().mapToLong(List::size).sum();
                out.add(new SheetGrid(sheet.getSheetName(), rows));
            }
            return out;
        } catch (EncryptedDocumentException e) {
            throw new SheetException.Protected(e);
        } catch (IOException | IllegalArgumentException | POIXMLException | RecordFormatException e) {
            throw new SheetException.Unreadable("The workbook cannot be read: " + e.getMessage(), e);
        }
    }

    private static List<List<SheetCell>> rows(Sheet sheet, DataFormatter f, long budget) {
        List<List<SheetCell>> rows = new ArrayList<>();
        long cells = 0;
        for (Row row : sheet) { // physical rows only, in order
            while (rows.size() < row.getRowNum()) {
                rows.add(new ArrayList<>()); // a row with nothing in it
            }
            List<SheetCell> cellsOfRow = new ArrayList<>();
            for (int c = 0; c < Math.max(row.getLastCellNum(), 0); c++) {
                cellsOfRow.add(cell(row.getCell(c), f));
            }
            trimTrailingBlanks(cellsOfRow);
            cells += cellsOfRow.size();
            if (cells > budget) {
                throw new SheetException.TooLarge("Sheet '" + sheet.getSheetName() + "'", budget);
            }
            rows.add(cellsOfRow);
        }
        for (CellRangeAddress m : sheet.getMergedRegions()) {
            SheetCell top = at(rows, m.getFirstRow(), m.getFirstColumn());
            if (top.blank()) {
                continue;
            }
            for (int r = m.getFirstRow() + 1; r <= m.getLastRow() && r < rows.size(); r++) {
                put(rows.get(r), m.getFirstColumn(), top);
            }
        }
        while (!rows.isEmpty() && rows.getLast().isEmpty()) {
            rows.removeLast();
        }
        return rows;
    }

    private static SheetCell cell(@Nullable Cell c, DataFormatter f) {
        if (c == null) {
            return SheetCell.BLANK;
        }
        String text = f.formatCellValue(c).strip();
        if (text.isEmpty()) {
            return SheetCell.BLANK;
        }
        CellType type = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        SheetCell.Kind kind = switch (type) {
            case NUMERIC -> DateUtil.isCellDateFormatted(c) ? SheetCell.Kind.DATE : SheetCell.Kind.NUMBER;
            case BOOLEAN -> SheetCell.Kind.BOOLEAN;
            default -> SheetCell.Kind.TEXT; // STRING, and ERROR as shown ("#N/A")
        };
        return new SheetCell(text, kind);
    }

    private static void trimTrailingBlanks(List<SheetCell> row) {
        while (!row.isEmpty() && row.getLast().blank()) {
            row.removeLast();
        }
    }

    private static SheetCell at(List<List<SheetCell>> rows, int r, int c) {
        return r < rows.size() && c < rows.get(r).size() ? rows.get(r).get(c) : SheetCell.BLANK;
    }

    private static void put(List<SheetCell> row, int c, SheetCell cell) {
        while (row.size() <= c) {
            row.add(SheetCell.BLANK);
        }
        row.set(c, cell);
    }
}
