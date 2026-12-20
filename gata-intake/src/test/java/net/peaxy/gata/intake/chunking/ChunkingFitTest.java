package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.profile.OutlineAgreement;
import net.peaxy.gata.intake.extraction.profile.ProfileScore;
import net.peaxy.gata.intake.extraction.structure.Diagnostic;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Step 400 measures the structure it chunks as a profile evaluation measures one. */
class ChunkingFitTest {

    private static Section numbered(String number, String title, String text, int element) {
        return new Section(SectionKind.NUMBERED, number, title, 2, false,
                List.of(new Unit.Prose(text, List.of(new ElementRef(0, element, BBox.NONE)))), List.of());
    }

    private static StructuredDocument doc(List<Diagnostic> diagnostics) {
        Section chapter = new Section(SectionKind.CHAPTER, "3", "CHAPTER 3 BRAKES", 1, false, List.of(), List.of(
                numbered("3-1", "INTRODUCTION", "This chapter covers the air brakes of Peterbilt Trucks.", 1),
                numbered("3-2", "AIR DRYER", "Drain the air dryer daily.", 2),
                numbered("3-3", "GOVERNOR", "Check the governor cut-out pressure.", 3)));
        Section root = new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(chapter));
        return new StructuredDocument("Brakes", null, "test", root, Map.of(), diagnostics);
    }

    @Test
    void theFitIsTheProfileScoreAndTheOutlineAgreement() {
        StructuredDocument d = doc(List.of());

        ChunkingStepHandler.Fit fit = ChunkingStepHandler.fit(d, 4);

        assertEquals(ProfileScore.of(d, 4, 0).score(), fit.score(), 1e-12);
        assertEquals(OutlineAgreement.of(d).overall(), fit.agreement());
        assertNull(fit.agreement(), "no page labels or contents to measure against");
        assertTrue(fit.score() > 0.5, "numbered sections that count up: " + fit.score());
    }

    @Test
    void numbersOutOfSequenceCostTheirPenalty() {
        StructuredDocument d = doc(List.of(new Diagnostic(Diagnostic.Code.NUMBERING_OUT_OF_SEQUENCE, "6 after 3-3",
                new ElementRef(0, 4, BBox.NONE))));

        assertEquals(ProfileScore.of(d, 4, 1).score(), ChunkingStepHandler.fit(d, 4).score(), 1e-12);
        assertTrue(ChunkingStepHandler.fit(d, 4).score() < ChunkingStepHandler.fit(doc(List.of()), 4).score());
    }

    @Test
    void scoresAreRoundedToThreeDecimalsInTheDetails() {
        assertEquals(0.667, ChunkingStepHandler.round(2.0 / 3), 1e-12);
        assertEquals(1.0, ChunkingStepHandler.round(0.99999), 1e-12);
    }
}
