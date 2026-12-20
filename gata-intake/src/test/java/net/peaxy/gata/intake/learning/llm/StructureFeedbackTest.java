package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.extraction.profile.OutlineAgreement;
import net.peaxy.gata.intake.extraction.profile.ProfileEvaluation;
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
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructureFeedbackTest {

    private static final UUID DOC = UUID.nameUUIDFromBytes("brakes".getBytes());

    private static StructureFeedback withHeadings(String... headings) {
        return new StructureFeedback(DOC, "brakes.pdf", 0.5, null, headings.length, 0, 0, 0, List.of(), 0.2, null,
                Set.of(List.of(headings).stream().map(StructureFeedback::key).toArray(String[]::new)));
    }

    @Test
    void aRunInHeadingIsFoundWhateverItsPunctuation() {
        StructureFeedback f = withHeadings("3-1 INTRODUCTION", "CHAPTER 3 BRAKES");

        assertTrue(f.found("3-1. INTRODUCTION. This chapter covers the air brakes."));
        assertTrue(f.found("CHAPTER 3 BRAKES"));
        assertFalse(f.found("3-2. STEP 2. Check the air dryer."));
    }

    @Test
    void aShortHeadingMustMatchTheWholeLine() {
        StructureFeedback f = withHeadings("a", "12");

        assertTrue(f.found("(a)"));
        assertFalse(f.found("a brake chamber is mounted on the axle"), "\"a\" alone is not a prefix to trust");
        assertFalse(f.found("12 Click OK"));
    }

    @Test
    void keysAreLettersAndDigitsInLowerCase() {
        assertEquals("31introduction", StructureFeedback.key("3-1. INTRODUCTION."));
        assertEquals("", StructureFeedback.key("-- . --"));
    }

    private static ElementRef ref(int i) {
        return new ElementRef(0, i, BBox.NONE);
    }

    private static Section numbered(String number, String title, List<Unit> units) {
        return new Section(SectionKind.NUMBERED, number, title, 2, false, units, List.of());
    }

    @Test
    void aBuiltDocumentGivesItsEmptyHeadingsLargestSectionAndFoundHeadings() {
        Section chapter = new Section(SectionKind.CHAPTER, "3", "CHAPTER 3 BRAKES", 1, false, List.of(), List.of(
                numbered("3-1", "INTRODUCTION", List.of(new Unit.Prose("This chapter covers the air brakes.", List.of(ref(1))))),
                numbered("6", "Click OK", List.of()),
                numbered("3-2", "AIR DRYER", List.of(new Unit.Prose("Drain the air dryer daily. ".repeat(20), List.of(ref(2)))))));
        Section root = new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(chapter));
        StructuredDocument doc = new StructuredDocument("Brakes", null, "test", root, Map.of(),
                List.of(new Diagnostic(Diagnostic.Code.NUMBERING_OUT_OF_SEQUENCE, "6 after 3-1", ref(3))));
        ProfileEvaluation e = new ProfileEvaluation(doc, ProfileScore.of(doc, 4, 1), OutlineAgreement.of(doc));

        StructureFeedback f = StructureFeedback.of(DOC, "brakes.pdf", e);

        assertEquals(4, f.sections());
        assertEquals(1, f.outOfSequence());
        assertEquals(1, f.emptySections());
        assertEquals(List.of("6 Click OK"), f.emptyHeadings());
        assertEquals("CHAPTER 3 BRAKES > 3-2 AIR DRYER", f.largestHeading());
        assertTrue(f.largestShare() > 0.9);
        assertTrue(f.found("3-2. AIR DRYER. Drain the air dryer daily."));
        assertFalse(f.found("3-3. STEP 3. Check the governor."));
        assertNull(f.agreement());
    }
}
