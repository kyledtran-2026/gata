package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.facet.FacetKind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FacetTextTest {

    @Test
    void aModelIsStoredWithoutTheWordModelAndItsMake() {
        List<String> makes = List.of("Peterbilt");
        for (String written : List.of("330", "Model 330", "MODEL330", "Peterbilt 330", "Peterbilt Model 330", "model: 330")) {
            assertEquals("330", FacetText.value(FacetKind.MODEL, written, makes), written);
        }
        assertEquals("Peterbilt", FacetText.value(FacetKind.MODEL, "Peterbilt", makes), "nothing would be left");
        assertEquals("Modular X", FacetText.value(FacetKind.MODEL, "Modular X", makes));
    }

    @Test
    void spellingsOfOneCodeHaveOneKey() {
        for (String written : List.of("PX-9", "PX 9", "px9", "PX\u20119")) {
            assertEquals("px9", FacetText.key(written), written);
        }
        assertEquals("paccar px9", FacetText.key("PACCAR PX-9"));
        assertEquals("operators manual", FacetText.key("Operator\u2019s Manual"));
        assertEquals("", FacetText.key(" - "));
    }

    @Test
    void aliasesAreTheWaysACodeIsWritten() {
        assertEquals(List.of("PX-9", "PX9", "PX 9"), FacetText.aliases(FacetKind.COMPONENT, "PACCAR PX-9"));
        assertEquals(List.of("T-680", "T 680"), FacetText.aliases(FacetKind.MODEL, "T680"));
        assertEquals(List.of(), FacetText.aliases(FacetKind.MODEL, "348"));
        assertEquals(List.of(), FacetText.aliases(FacetKind.COMPONENT, "Eaton Endurant"));
        assertEquals(List.of(), FacetText.aliases(FacetKind.YEAR, "2017"));
    }

    @Test
    void onlyAListOfNumbersIsSplit() {
        assertEquals(List.of("325", "330", "337", "348"), FacetText.split(FacetKind.MODEL, "325, 330, 337, and 348"));
        assertEquals(List.of("567", "579"), FacetText.split(FacetKind.MODEL, "567/579"));
        assertEquals(List.of("Command and Control"), FacetText.split(FacetKind.MODEL, "Command and Control"));
        assertEquals(List.of("Steer Axle and Hub 7"), FacetText.split(FacetKind.COMPONENT, "Steer Axle and Hub 7"));
    }
}
