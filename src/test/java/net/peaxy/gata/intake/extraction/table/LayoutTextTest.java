package net.peaxy.gata.intake.extraction.table;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The two LAYOUT tables of SG818-SZ-MMM-010. */
class LayoutTextTest {

    @Test
    void stampIsOneLine() {
        // 10405 on 3-266.
        assertEquals("PRELIMINARY", LayoutText.render(List.of(List.of("")),
                List.of(new NormalizedTable.Row(1, List.of("PRELIMINARY"), 400))));
    }

    @Test
    void formKeepsItsFieldNamesOncePerRow() {
        // 10576, the deficiency report form on the last page: MinerU repeats merged cells.
        String text = LayoutText.render(
                List.of(List.of("1. PUBLICATION NUMBER", "1. PUBLICATION NUMBER", "2. VOL/PART", "2. VOL/PART",
                        "3. REV/DATE OR CHG/DATE", "4. SYSTEM/EQUIPMENT ID")),
                List.of(new NormalizedTable.Row(1, List.of("5. TITLE OF PUBLICATION", "", "", "",
                                "6. REPORT CONTROL NUMBER", ""), 1262),
                        new NormalizedTable.Row(2, List.of("7. RECOMMEND CHANGES TO PUBLICATION", "", "", "", "", ""), 1262),
                        new NormalizedTable.Row(3, List.of("7. RECOMMEND CHANGES TO PUBLICATION", "", "", "", "", ""), 1262)));

        assertEquals("""
                1. PUBLICATION NUMBER | 2. VOL/PART | 3. REV/DATE OR CHG/DATE | 4. SYSTEM/EQUIPMENT ID
                5. TITLE OF PUBLICATION | 6. REPORT CONTROL NUMBER
                7. RECOMMEND CHANGES TO PUBLICATION""", text);
    }

    @Test
    void emptyTableHasNoText() {
        assertEquals("", LayoutText.render(List.of(List.of("", "")), List.of()));
    }
}
