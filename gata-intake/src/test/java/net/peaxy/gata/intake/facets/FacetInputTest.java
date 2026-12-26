package net.peaxy.gata.intake.facets;

import net.peaxy.gata.intake.facets.FacetInput.Document;
import net.peaxy.gata.intake.facets.FacetInput.Mention;
import net.peaxy.gata.intake.facets.FacetInput.Passage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FacetInputTest {

    private static Document document(List<Passage> passages) {
        return new Document("1637661964_medium_duty_operators_manual.pdf", "medium duty operators manual: OPERATOR'S MANUAL",
                null, List.of("Peterbilt Trucks", "Service Manuals"), List.of("1 INTRODUCTION", "2 SAFETY"), passages);
    }

    @Test
    void modelsNamedDeepInTheDocumentAreInTheInputWithTheirCount() {
        Document doc = document(List.of(new Passage(0, "OPERATOR'S MANUAL"),
                new Passage(39, "Weights for Models 325, 330, 337 and 348 are listed below."),
                new Passage(61, "On the MODEL 348 only"), new Passage(80, "The Model 348 has"),
                new Passage(90, "a Peterbilt 330 with")));

        assertEquals(List.of(new Mention("MODEL 348", 2, 62), new Mention("Models 325, 330, 337 and 348", 1, 40),
                new Mention("Peterbilt 330", 1, 91)), FacetInput.mentions(doc));
        String prompt = FacetInput.of(doc, 5, 8000).prompt();
        assertTrue(prompt.contains("- \"MODEL 348\" (2 times, first on page 62)"), prompt);
        assertTrue(prompt.contains("- 1 INTRODUCTION"), prompt);
        assertFalse(prompt.contains("are listed below"), "page 40 is not one of the first pages");
    }

    @Test
    void aPassageWithMakeAndModelIsCountedOnce() {
        assertEquals(List.of(new Mention("Peterbilt Model 520", 1, 1)),
                FacetInput.mentions(document(List.of(new Passage(0, "the Peterbilt Model 520 truck")))));
    }

    @Test
    void aListInCapitalsIsOneMention() {
        assertEquals(List.of(new Mention("MODELS 325, 330, AND 348", 1, 1)),
                FacetInput.mentions(document(List.of(new Passage(0, "MODELS 325, 330, AND 348 OPERATOR'S MANUAL")))));
    }

    @Test
    void ordinaryNumbersAreNoMentions() {
        assertEquals(List.of(), FacetInput.mentions(document(List.of(
                new Passage(0, "Service 500 hours. Remodel 200. See page 348. Torque 520 lb-ft. Model year 2017.")))));
    }

    @Test
    void indexEntriesOfAComponentManualAreNoMentions() {
        Document doc = new Document("1637242146_paccar_transmission_operators_manual.pdf",
                "paccar transmission operators manual: PACCAR TRANSMISSIONS Operator's Manual 12 Speed", null,
                List.of("Peterbilt Trucks"), List.of(), List.of(new Passage(0, "PACCAR 579"),
                new Passage(80, "Towing 34 Transmission 27, 33 Transmission 17 Transmissions 32 Engine 45")));

        assertEquals(List.of(new Mention("PACCAR 579", 1, 1)), FacetInput.mentions(doc));
    }

    @Test
    void theInputStaysWithinItsLimitAndKeepsTheMentions() {
        List<Passage> passages = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            passages.add(new Passage(0, "Read this section before you drive the vehicle, passage " + i + "."));
        }
        passages.add(new Passage(200, "Model 337"));

        FacetInput input = FacetInput.of(document(passages), 5, 8000);

        assertTrue(input.prompt().length() <= 8000, "length " + input.prompt().length());
        assertTrue(input.prompt().length() > 7000, "the opening pages use what is left");
        assertTrue(input.prompt().contains("Model 337"));
    }

    @Test
    void theHashFollowsTheText() {
        FacetInput a = FacetInput.of(document(List.of(new Passage(0, "Model 337"))), 5, 8000);
        FacetInput b = FacetInput.of(document(List.of(new Passage(0, "Model 337"))), 5, 8000);
        FacetInput c = FacetInput.of(document(List.of(new Passage(0, "Model 348"))), 5, 8000);

        assertEquals(a.sha256(), b.sha256());
        assertNotEquals(a.sha256(), c.sha256());
    }

    @Test
    void aNumberIsNeverCutInTwo() {
        assertEquals("Model", FacetInput.cut("Model 3480", 9));
        assertEquals("", FacetInput.cut("3480", 3));
    }
}
