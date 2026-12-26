package net.peaxy.gata.core.rerank;

import net.peaxy.gata.core.facet.DocumentFacet;
import net.peaxy.gata.core.facet.FacetKind;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RerankPassageTest {

    private static final UUID DOCUMENT = UUID.fromString("0195f0c2-0000-7000-8000-00000000d0c1");

    private static DocumentFacet facet(FacetKind kind, String value) {
        return new DocumentFacet(DOCUMENT, kind, value, List.of());
    }

    @Test
    void whatTheDocumentCoversComesFirst() {
        assertEquals("Covers: Peterbilt 325, 330\nManual\n5-13 Lubrication\n\nCheck the lock.", RerankPassage.of(List.of(
                facet(FacetKind.MAKE, "Peterbilt"), facet(FacetKind.MODEL, "325"), facet(FacetKind.MODEL, "330")),
                "Manual\n5-13 Lubrication", "Check the lock."));
    }

    @Test
    void theOrderOfTheFacetsDoesNotChangeTheText() {
        List<DocumentFacet> facets = List.of(facet(FacetKind.YEAR, "2017"), facet(FacetKind.COMPONENT, "PACCAR PX-9"),
                facet(FacetKind.MODEL, "579"), facet(FacetKind.MODEL, "567"), facet(FacetKind.MAKE, "Peterbilt"));

        assertEquals("Covers: Peterbilt 567, 579; PACCAR PX-9 (2017)", RerankPassage.covers(facets));
        assertEquals(RerankPassage.covers(facets), RerankPassage.covers(facets.reversed()));
    }

    @Test
    void withoutEquipmentThereIsNoFirstLine() {
        assertEquals("Manual\n\nText", RerankPassage.of(List.of(), "Manual", "Text"));
        assertEquals("", RerankPassage.covers(List.of(facet(FacetKind.MAKE, "Peterbilt"), facet(FacetKind.DOC_TYPE, "Manual"))));
    }

    @Test
    void aLongPassageIsCutAtAWord() {
        String passage = RerankPassage.of(List.of(), "", "7552214 ".repeat(2000));

        assertTrue(passage.length() <= RerankPassage.MAX_CHARS);
        assertTrue(passage.endsWith("7552214"));
    }
}
