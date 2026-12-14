package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Names for chapters and appendices that are only a label, as in the AWE appendix volumes. */
class SectionNamerTest {

    private static final String DOC_ID = "SG818-SZ-MMM-080";

    private static Unit.Prose prose(int page, String text) {
        return new Unit.Prose(text, List.of(new ElementRef(page, page * 10, new BBox(100, 100, 900, 120))));
    }

    private static Section section(SectionKind kind, String number, String title, boolean synthetic, List<Unit> units,
                                   Section... children) {
        return new Section(kind, number, title, 1, synthetic, units, List.of(children));
    }

    private static Section appendix(String key, String title, int firstPage, int lastPage, Section... children) {
        List<Unit> units = new ArrayList<>();
        for (int p = firstPage; p <= lastPage; p++) {
            units.add(prose(p, "Text on page " + p + "."));
        }
        return section(SectionKind.APPENDIX, key, title, title.equals("APPENDIX " + key), units, children);
    }

    private static Section root(List<Unit> frontMatter, Section... children) {
        return new Section(SectionKind.ROOT, null, "", 0, false, frontMatter, List.of(children));
    }

    private static Unit.Navigation contents(String... entries) {
        return new Unit.Navigation(List.of(entries), new ElementRef(1, 5, BBox.NONE));
    }

    private static Map<Integer, List<String>> headers(int pages) {
        Map<Integer, List<String>> h = new HashMap<>();
        for (int p = 0; p < pages; p++) {
            h.put(p, new ArrayList<>(List.of(DOC_ID)));
        }
        return h;
    }

    private static String title(SectionNamer.Result r, int child) {
        return r.root().children().get(child).title();
    }

    @Test
    void aLabelOnlyAppendixIsNamedFromTheContents() {
        Section root = root(List.of(contents(
                        "APPENDIX J ALLEN-BRADLEY 1756 CONTROLLER ........ J-1",
                        "APPENDIX K MVI56-DFCM USER MANUAL ........ K-1")),
                appendix("J", "APPENDIX J", 10, 12), appendix("K", "APPENDIX K", 13, 15));

        SectionNamer.Result r = SectionNamer.name(root, headers(20), DOC_ID);

        assertEquals("APPENDIX J ALLEN-BRADLEY 1756 CONTROLLER", title(r, 0));
        assertEquals("APPENDIX K MVI56-DFCM USER MANUAL", title(r, 1));
        assertEquals(2, r.namings().size());
        assertEquals(SectionNamer.Source.CONTENTS, r.namings().getFirst().source());
        assertTrue(r.root().children().get(1).synthetic(), "the flag still says the heading was not in the text");
    }

    @Test
    void aLabelAloneTakesTheNextContentsLine() {
        Section root = root(List.of(prose(1, "APPENDIX K\nProSoft MVI56-DFCM User Manual . . . 4\nAPPENDIX L\nAPPENDIX M")),
                appendix("K", "APPENDIX K", 10, 12), appendix("L", "APPENDIX L", 13, 14));

        SectionNamer.Result r = SectionNamer.name(root, headers(20), DOC_ID);

        assertEquals("APPENDIX K ProSoft MVI56-DFCM User Manual", title(r, 0));
        assertEquals("APPENDIX L", title(r, 1)); // the next line is another label
    }

    @Test
    void aContentsLineReadAsAHeadingNamesTheAppendixLater() {
        // MinerU read the contents line as a title, which opened APPENDIX K in the front matter.
        Section fromContents = section(SectionKind.APPENDIX, "K", "APPENDIX K MVI56-DFCM USER MANUAL ..... K-1", false, List.of());
        Section root = root(List.of(), fromContents, appendix("K", "APPENDIX K", 10, 12));

        SectionNamer.Result r = SectionNamer.name(root, headers(20), DOC_ID);

        assertSame(fromContents, r.root().children().getFirst());
        assertEquals("APPENDIX K MVI56-DFCM USER MANUAL", title(r, 1));
    }

    @Test
    void aBoundInManualsOwnContentsIsNotRead() {
        Section vendor = section(SectionKind.TITLED, null, "Contents", false,
                List.of(contents("Appendix L Troubleshooting ..... 88")));
        Section root = root(List.of(), appendix("K", "APPENDIX K MVI56-DFCM USER MANUAL", 10, 12, vendor),
                appendix("L", "APPENDIX L", 13, 14));

        SectionNamer.Result r = SectionNamer.name(root, headers(20), DOC_ID);

        assertEquals("APPENDIX L", title(r, 1));
        assertTrue(r.namings().isEmpty());
    }

    @Test
    void theRunningHeaderNamesAnAppendixTheContentsDoesNot() {
        Map<Integer, List<String>> h = headers(20);
        for (int p = 10; p <= 15; p++) {
            if (p != 12) {
                h.get(p).add("MVI56-DFCM ♦ ControlLogix Platform User Manual " + (p + 30)); // page numbers vary
            }
        }
        h.get(12).add("Installing the Module");
        Section root = root(List.of(), appendix("K", "APPENDIX K", 10, 15));

        SectionNamer.Result r = SectionNamer.name(root, h, DOC_ID);

        assertEquals("APPENDIX K MVI56-DFCM ♦ ControlLogix Platform User Manual", title(r, 0));
        assertEquals(SectionNamer.Source.RUNNING_HEADER, r.namings().getFirst().source());
    }

    @Test
    void aConstantHeaderKeepsItsNumber() {
        Map<Integer, List<String>> h = headers(20);
        for (int p = 10; p <= 12; p++) {
            h.get(p).add("ControlLogix 5580");
        }
        SectionNamer.Result r = SectionNamer.name(root(List.of(), appendix("K", "APPENDIX K", 10, 12)), h, DOC_ID);

        assertEquals("APPENDIX K ControlLogix 5580", title(r, 0));
    }

    @Test
    void aRareOrDocumentWideHeaderNamesNothing() {
        Map<Integer, List<String>> h = headers(20);
        h.get(10).add("Installing the Module");            // one page of six
        for (int p = 0; p < 20; p++) {
            h.get(p).add("CVN 78 AWE TECHNICAL MANUAL");    // every page: the volume's own head
        }
        Section root = root(List.of(), appendix("K", "APPENDIX K", 10, 15));

        SectionNamer.Result r = SectionNamer.name(root, h, DOC_ID);

        assertEquals("APPENDIX K", title(r, 0));
        assertSame(root, r.root());
    }

    @Test
    void aTitledAppendixAndSectionsAreLeftAlone() {
        Section sectionII = new Section(SectionKind.SECTION, "II", "SECTION II", 2, false, List.of(prose(11, "x")), List.of());
        Section root = root(List.of(contents("APPENDIX K Other Name K-1", "SECTION II REPAIR 6-40")),
                appendix("K", "APPENDIX K PROSOFT MANUAL", 10, 12, sectionII));

        SectionNamer.Result r = SectionNamer.name(root, headers(20), DOC_ID);

        assertEquals("APPENDIX K PROSOFT MANUAL", title(r, 0));
        assertEquals("SECTION II", r.root().children().getFirst().children().getFirst().title());
        assertSame(root, r.root());
    }

    @Test
    void contentsNamesLoseLeadersAndPageReferences() {
        assertEquals("MVI56-DFCM USER MANUAL", SectionNamer.cleanContentsName("MVI56-DFCM USER MANUAL ........ K-1"));
        assertEquals("CORRECTIVE MAINTENANCE", SectionNamer.cleanContentsName("CORRECTIVE MAINTENANCE 6-1"));
        assertEquals("Model 1756-L73 Controller", SectionNamer.cleanContentsName("Model 1756-L73 Controller . . . . 12"));
        assertEquals("ControlLogix 5580 Controllers", SectionNamer.cleanContentsName("ControlLogix 5580 Controllers"));
        assertEquals("ControlLogix 5580", SectionNamer.cleanContentsName("ControlLogix 5580"));
        assertNull(SectionNamer.cleanContentsName("........ K-1"));
        assertNull(SectionNamer.cleanContentsName(""));
    }
}
