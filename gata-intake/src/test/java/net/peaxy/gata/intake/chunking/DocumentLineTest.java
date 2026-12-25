package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The titles and file names are those of real manuals whose chunks could not be told apart by title alone. */
class DocumentLineTest {

    private static String line(@Nullable String id, @Nullable String title, String filename, @Nullable String subject) {
        return DocumentLine.of(new StructuredDocument(title, id, "t",
                new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of()), Map.of(), List.of()), filename, subject);
    }

    @Test
    void theFileNameSaysWhichTruckWhenTheTitleDoesNot() {
        assertEquals("model 520 operators manual",
                line(null, "OPERATOR’S MANUAL", "1637661855_model_520_operators_manual.pdf", null));
        assertEquals("model 579 567 operators manual",
                line(null, "OPERATOR’S MANUAL", "1637661818_model_579_567_operators_manual.pdf", null));
        assertEquals("medium duty operators manual",
                line(null, "OPERATOR'S MANUAL", "1637661964_medium_duty_operators_manual.pdf", null));
        assertEquals("conventional model maintenance manual",
                line(null, "MAINTENANCE", "1637241456_conventional_model_maintenance_manual.pdf", null));
        assertEquals("paccar px-9 operators manual 2017",
                line(null, "PACCAR PX-9", "1637661358_paccar_px-9_operators_manual_2017.pdf", null));
    }

    @Test
    void aTitleThatAddsWordsFollowsTheFileName() {
        assertEquals("paccar steer axle operators manual 2018: AXLES",
                line(null, "AXLES", "paccar_steer_axle_operators_manual_2018.pdf", null));
        assertEquals("md opman y53-6113-1a1 print 1: MODEL535 MODEL537",
                line(null, "MODEL535 MODEL537", "1637661729_md_opman_y53-6113-1a1_print_1.pdf", null));
        assertEquals("lfna220covers en: OPERATOR’S MANUAL",
                line(null, "OPERATOR’S MANUAL", "1637661966_lfna220covers_-en.pdf", null));
    }

    @Test
    void aTitleThatSaysItAllStandsAlone() {
        assertEquals("HP-200 Pump Service Notes", line(null, "HP-200 Pump Service Notes", "hp-200-pump-service-notes.md", null));
    }

    @Test
    void aPrintedIdNamesTheDocument() {
        assertEquals("SG818-SZ-MMM-030 Platform Maintenance Manual",
                line("SG818-SZ-MMM-030", "Platform Maintenance Manual", "vol_3_platform.pdf", null));
        assertEquals("TM-4410 Lift Manual", line("TM-4410", "TM-4410 Lift Manual", "lift_manual_final.pdf", null));
        assertEquals("TM-4410", line("TM-4410", null, "lift_manual_final.pdf", null));
    }

    @Test
    void aSubjectLeads() {
        assertEquals("Peterbilt Model 520: OPERATOR’S MANUAL",
                line(null, "OPERATOR’S MANUAL", "1637661855_model_520_operators_manual.pdf", "Peterbilt Model 520"));
        assertEquals("Peterbilt Model 520 Operator's Manual",
                line(null, "OPERATOR’S MANUAL", "x.pdf", "Peterbilt Model 520 Operator's Manual"));
        assertEquals("Aircraft elevators: SG818-SZ-MMM-030 Platform Maintenance Manual",
                line("SG818-SZ-MMM-030", "Platform Maintenance Manual", "x.pdf", "Aircraft elevators"));
        assertEquals("Peterbilt Model 520", line(null, null, "scan0001.pdf", "Peterbilt Model 520"));
    }

    @Test
    void aFileNameThatSaysNothingIsLeftOut() {
        for (String name : new String[]{"scan0001.pdf", "2021_05_14.pdf", "x.pdf", "1637661855.pdf",
                "3f2a9c1e-77aa-4c1b-9d2e-0123456789ab.pdf"}) {
            assertEquals("Lift Manual", line(null, "Lift Manual", name, null), name);
        }
        assertEquals("scan0001", line(null, null, "scan0001.pdf", null), "nothing else names the document");
        assertEquals("parts list", line(null, null, "parts_list.xlsx", null));
    }

    @Test
    void anImageHasItsSubjectAndFileName() {
        assertEquals("pump-gauge", DocumentLine.ofImage("pump-gauge.png", null));
        assertEquals("Peterbilt Model 520: pump-gauge", DocumentLine.ofImage("pump-gauge.png", "Peterbilt Model 520"));
    }
}
