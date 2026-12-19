package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.TableImageReader.Outcome;
import net.peaxy.gata.intake.llm.LlmService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The checks on the grid the vision model returns for one table page. */
class TableImageReaderTest {

    private LlmService llm;

    private static Outcome tidy(int expectedColumns, List<List<String>> rows) {
        return TableImageReader.tidy(rows, expectedColumns, "model", 10);
    }

    @BeforeEach
    void setUp() {
        llm = mock(LlmService.class);
        when(llm.visionModel()).thenReturn("test-vision-model");
    }

    @Test
    void shortRowsAreFilledOnTheRightAndEmptyRowsDropped() {
        Outcome.Read r = assertInstanceOf(Outcome.Read.class, tidy(0, List.of(
                List.of("PART NUMBER", "DESCRIPTION", "QTY", "UOC"),
                List.of("7A20520", "PLATFORM  MN\nPNL", "2", ""),
                List.of("", "", "", ""),
                List.of("7A20521", "BRACKET", "4", "A"),
                List.of("7A20522", "SCREW", "10", "B"),
                List.of("7A20523", "WASHER"))));

        assertEquals(4, r.columns());
        assertEquals(5, r.rows().size());
        assertEquals(List.of("7A20520", "PLATFORM MN PNL", "2", ""), r.rows().get(1));
        assertEquals(List.of("7A20523", "WASHER", "", ""), r.rows().getLast());
        assertEquals(1, r.paddedRows());
    }

    @Test
    void rowsWrittenAtFullWidthWithEmptyLastCellsCountAsFull() {
        // A parts list whose last column is mostly empty: the model writes "" and the rows are full.
        Outcome.Read r = assertInstanceOf(Outcome.Read.class, tidy(3, List.of(
                List.of("A", "B", ""),
                List.of("C", "D", ""),
                List.of("E", "F", ""))));

        assertEquals(0, r.paddedRows());
    }

    @Test
    void continuationPageMustHaveTheTablesColumns() {
        Outcome.Failed f = assertInstanceOf(Outcome.Failed.class, tidy(3, List.of(
                List.of("7A20520", "PLATFORM", "2", "X"),
                List.of("7A20521", "BRACKET", "4", "Y"))));

        assertTrue(f.error().contains("beyond 3 columns"), f.error());
    }

    @Test
    void emptyCellsBeyondTheWidthAreDropped() {
        Outcome.Read r = assertInstanceOf(Outcome.Read.class, tidy(2, List.of(
                List.of("A", "B", ""),
                List.of("C", "D"))));

        assertEquals(List.of("A", "B"), r.rows().getFirst());
    }

    @Test
    void raggedGridIsRejected() {
        Outcome.Failed f = assertInstanceOf(Outcome.Failed.class, tidy(4, List.of(
                List.of("A", "B", "C", "D"),
                List.of("E", "F"),
                List.of("G", "H"),
                List.of("I", "J", "K", "L"))));

        assertTrue(f.error().startsWith("Only 2 of 4 rows"), f.error());
    }

    @Test
    void mostlyIllegiblePageIsRejected() {
        Outcome.Failed f = assertInstanceOf(Outcome.Failed.class, tidy(2, List.of(
                List.of("PART", "QTY"),
                List.of("[illegible]", "[illegible]"),
                List.of("[ILLEGIBLE]", "2"))));

        assertTrue(f.error().contains("illegible"), f.error());
    }

    @Test
    void noRowsIsAFailure() {
        assertInstanceOf(Outcome.Failed.class, tidy(0, List.of(List.of("", ""))));
    }

    @Test
    void widthIsTheLengthMostRowsHave() {
        assertEquals(3, TableImageReader.mostCommonLength(List.of(
                List.of("a", "b", "c"), List.of("a", "b", "c"), List.of("a", "b"))));
        assertEquals(3, TableImageReader.mostCommonLength(List.of(List.of("a", "b", "c"), List.of("a", "b"))));
    }

    @Test
    void continuationPromptNamesTheColumns() {
        TableImageReader reader = new TableImageReader(null, null);
        String prompt = reader.userPrompt(new TableImageReader.Context("SG818-SZ-MMM-040", "7-3 Parts List",
                "Table 7-8 Parts - Continued", "7-215", List.of("PART NUMBER", "DESCRIPTION", "QTY")));

        assertTrue(prompt.contains("3 columns: PART NUMBER | DESCRIPTION | QTY"), prompt);
    }
}