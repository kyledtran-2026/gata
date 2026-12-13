package net.peaxy.gata.intake.extraction.structure;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PageLabelsRepairTest {

    private static Map<Integer, String> labels(int firstIdx, String... labels) {
        Map<Integer, String> out = new TreeMap<>();
        for (int i = 0; i < labels.length; i++) {
            if (labels[i] != null) {
                out.put(firstIdx + i, labels[i]);
            }
        }
        return out;
    }

    @Test
    void sidewaysPageNumbersMissingADigitAreRestored() {
        // SG818-SZ-MMM-010, PDF pages 306..320: landscape pages print 1-208..1-216 sideways.
        Map<Integer, String> l = labels(305, "1-204", "1-205", "1-206", "1-207",
                "1-20", "1-20", "1-21", "1-21", "1-21", "1-21", "1-214", "1-21", "1-216", "1-217", "1-218");
        PageLabels.repairSequence(l);

        assertEquals(labels(305, "1-204", "1-205", "1-206", "1-207",
                "1-208", "1-209", "1-210", "1-211", "1-212", "1-213", "1-214", "1-215", "1-216", "1-217", "1-218"), l);
    }

    @Test
    void stepInTheNumberingIsKept() {
        // A blank facing page that is not in the PDF: 2-329 is followed by 2-331.
        Map<Integer, String> l = labels(10, "2-326", "2-327", "2-328", "2-329", "2-331", "2-332", "2-333", "2-334");
        Map<Integer, String> before = new TreeMap<>(l);
        PageLabels.repairSequence(l);

        assertEquals(before, l);
    }

    @Test
    void otherLabelsAndUnlabelledPagesAreLeftAlone() {
        Map<Integer, String> l = labels(0, "iii", "iv", null, "1-1", "1-2", "1-3", "FP-1", "1-5", "1-6");
        Map<Integer, String> before = new TreeMap<>(l);
        PageLabels.repairSequence(l);

        assertEquals(before, l);
    }

    @Test
    void shortGapThatCountsExactlyIsNumbered() {
        Map<Integer, String> l = labels(587, "2-248", "2-249", null, "2-251", "2-252");
        PageLabels.repairSequence(l);

        assertEquals("2-250", l.get(589));
    }

    @Test
    void gapThatDoesNotCountExactlyStaysUnlabelled() {
        Map<Integer, String> l = labels(0, "1-10", null, "1-13", null, null, null, "1-17", "2-1", null, "2-2");
        PageLabels.repairSequence(l);

        assertEquals(labels(0, "1-10", null, "1-13", null, null, null, "1-17", "2-1", null, "2-2"), l,
                "1-10..1-13 skips a number, three pages is too long a gap, 2-1..2-2 is one page apart");
    }
}
