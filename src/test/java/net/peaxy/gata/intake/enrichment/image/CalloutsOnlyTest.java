package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.intake.enrichment.image.ImageDescriber;
import net.peaxy.gata.intake.enrichment.image.ImageDescription;
import net.peaxy.gata.intake.enrichment.image.ImageKind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Labels that are not callouts move to visibleText, as on -010 page 958 (element 8639). */
class CalloutsOnlyTest {

    private static ImageDescription described(String visibleText, List<String> labels) {
        return new ImageDescription(ImageKind.DIAGRAM, false, "LSM system block diagram", "Boxes and wiring.",
                visibleText, labels);
    }

    @Test
    void calloutsStay() {
        ImageDescription d = described("SEND TO", List.of("1: SEND TO MAIN DECK", "C: power connector", "A1 - valve",
                "(12) brake solenoid", "7. STATOR #1"));

        assertSame(d, ImageDescriber.calloutsOnly(d));
    }

    @Test
    void boxNamesMoveToVisibleTextWithoutTheModelsWords() {
        ImageDescription d = ImageDescriber.calloutsOnly(described("TRUNK EQUIPMENT", List.of(
                "STATOR SWITCH #1: switches power to stator 1",
                "BRAKE SOLENOID (8) points to the solenoids on the brake",
                "3: SEND TO 3rd DECK",
                "OVERSPEED DEVICE")));

        assertEquals("TRUNK EQUIPMENT\nSTATOR SWITCH #1\nBRAKE SOLENOID (8)\nOVERSPEED DEVICE", d.visibleText());
        assertEquals(List.of("3: SEND TO 3rd DECK"), d.labels());
    }

    @Test
    void namesAlreadyInVisibleTextAreNotRepeated() {
        ImageDescription d = ImageDescriber.calloutsOnly(described("WIRING HARNESS\nMOTOR",
                List.of("Wiring Harness", "Motor: drives the ram", "Gearbox Assembly")));

        assertEquals("WIRING HARNESS\nMOTOR\nGearbox Assembly", d.visibleText());
        assertEquals(List.of(), d.labels());
    }

    @Test
    void visibleTextStaysUnderItsLimit() {
        List<String> labels = java.util.stream.IntStream.range(0, 40)
                .mapToObj(i -> "BOX NAME NUMBER " + i + " WITH A LONG PRINTED TITLE THAT GOES ON AND ON FOR A WHILE: what it is")
                .toList();
        ImageDescription d = ImageDescriber.calloutsOnly(described("x".repeat(1400), labels));

        assertEquals(true, d.visibleText().length() <= ImageDescriber.MAX_VISIBLE_TEXT_WITH_LABELS);
    }
}
