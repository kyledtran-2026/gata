package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.ReferenceFinder.Kind;
import net.peaxy.gata.intake.chunking.ReferenceFinder.Reference;
import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** References in chunk text, resolved within the document. */
class ReferenceFinderTest {

    private static ElementRef ref(int element) {
        return new ElementRef(element / 10, element, new BBox(100, 100, 900, 200));
    }

    private static Section numbered(String number, String title, Unit... units) {
        return new Section(SectionKind.NUMBERED, number, title, 3, false, List.of(units), List.of());
    }

    /**
     * sections(): 0 root, 1 CHAPTER 6, 2 6-4.2, 3 6-4.3 (Table 6-4), 4 6-4.4 (Figure 6-2 sheets 1 and 2).
     */
    private static final StructuredDocument DOC = new StructuredDocument("Platform Maintenance", "SG818-SZ-MMM-030",
            "mil-std", new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(
            new Section(SectionKind.CHAPTER, "6", "CHAPTER 6 CORRECTIVE MAINTENANCE", 1, false, List.of(), List.of(
                    numbered("6-4.2", "Removal", new Unit.Prose("Remove it.", List.of(ref(100)))),
                    numbered("6-4.3", "Torques", new Unit.Table(Caption.parse("Table 6-4 Torque Values"), "",
                            HtmlTable.empty(), List.of(new Unit.TablePart(ref(120), null, Unit.TablePart.Status.EXTRACTED,
                            HtmlTable.empty())))),
                    numbered("6-4.4", "Assembly",
                            new Unit.Figure(Unit.FigureKind.IMAGE, Caption.parse("Figure 6-2 Hinge (Sheet 1 of 2)"), "", null,
                                    "", false, ref(140)),
                            new Unit.Figure(Unit.FigureKind.IMAGE, Caption.parse("Figure 6-2 Hinge (Sheet 2 of 2)"), "", null,
                                    "", false, ref(150))))))),
            Map.of(), List.of());

    private static final ReferenceFinder FINDER = ReferenceFinder.of(DOC);

    private static Reference only(List<Reference> refs, Kind kind) {
        List<Reference> of = refs.stream().filter(r -> r.kind() == kind).toList();
        assertEquals(1, of.size(), refs.toString());
        return of.getFirst();
    }

    @Test
    void cuedAndKnownSectionNumbersAreReferences() {
        List<Reference> refs = FINDER.find("Perform paragraph 6-4.2. Then see 7-1.3, and repeat 6-4.3 if needed.", 4);

        assertEquals(List.of("6-4.2", "7-1.3", "6-4.3"), refs.stream().map(Reference::label).toList());
        assertEquals(Integer.valueOf(2), refs.get(0).targetSectionNo());
        assertNull(refs.get(1).targetSectionNo()); // cued, but not in this document
        assertEquals(Integer.valueOf(3), refs.get(2).targetSectionNo()); // known, no cue needed
    }

    @Test
    void numbersThatAreNotSectionsAreLeftOut() {
        List<Reference> refs = FINDER.find("Use 10-32 screws, torque 2.3 N·m, MS51957-28, see page 6-4.2, dated 2026-12-13.", 0);

        assertTrue(refs.isEmpty(), refs.toString());
    }

    @Test
    void aDottedNumberNeedsACue() {
        assertTrue(FINDER.find("Set the gap to 2.3 mm.", 0).isEmpty());
        assertEquals("4.2.1", only(FINDER.find("Refer to section 4.2.1.", 0), Kind.SECTION).label());
    }

    @Test
    void aSectionsReferenceToItselfIsLeftOut() {
        assertTrue(FINDER.find("Paragraph 6-4.2 describes removal.", 2).isEmpty());
    }

    @Test
    void tablesAndFiguresResolveToTheirSectionAndElement() {
        List<Reference> refs = FINDER.find("Torque per Table 6-4. See Figure 6-2, Sheet 2 and Figure 6-2. Table 9-9 lists more.", 0);

        Reference table = refs.get(0);
        assertEquals("Table 6-4", table.label());
        assertEquals(Integer.valueOf(3), table.targetSectionNo());
        assertEquals(Integer.valueOf(120), table.targetElementIndex());
        assertEquals("Figure 6-2 Sheet 2", refs.get(1).label());
        assertEquals(Integer.valueOf(150), refs.get(1).targetElementIndex());
        assertEquals("Figure 6-2", refs.get(2).label());
        assertEquals(Integer.valueOf(140), refs.get(2).targetElementIndex()); // the first sheet
        assertEquals("Table 9-9", refs.get(3).label());
        assertNull(refs.get(3).targetSectionNo());
        assertEquals(4, refs.size(), "the label numbers are not also section references");
    }

    @Test
    void siblingVolumesAreDocumentReferences() {
        List<Reference> refs = FINDER.find("Parts are listed in SG818-SZ-MMM-040; this volume is SG818-SZ-MMM-030.", 0);

        Reference doc = only(refs, Kind.DOCUMENT);
        assertEquals("SG818-SZ-MMM-040", doc.label());
        assertNull(doc.targetSectionNo());
        assertEquals(1, refs.size());
    }

    @Test
    void anIdTooPlainHasNoShape() {
        assertNull(ReferenceFinder.shapeOf("Manual"));
        assertNull(ReferenceFinder.shapeOf("12345678"));
        assertNull(ReferenceFinder.shapeOf("TM 9-1"));
        assertTrue(ReferenceFinder.shapeOf("TM9-1234-200-20").matcher("see TM9-5678-300-10 for").find());
    }

    @Test
    void eachReferenceIsListedOnce() {
        assertEquals(1, FINDER.find("See 6-4.2. As in paragraph 6-4.2, then 6-4.2 again.", 0).size());
    }
}
