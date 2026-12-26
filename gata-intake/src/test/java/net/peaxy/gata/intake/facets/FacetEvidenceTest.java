package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.facet.FacetKind;
import net.peaxy.gata.intake.facets.FacetEvidence.Accepted;
import net.peaxy.gata.intake.facets.FacetEvidence.Checked;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Only what the document's text backs is stored, whatever the model claims. */
class FacetEvidenceTest {

    private static FacetInput input(String... passages) {
        return FacetInput.of(new FacetInput.Document("1637661855_model_520_operators_manual.pdf",
                "model 520 operators manual", null, List.of("Peterbilt Trucks", "Service Manuals"), List.of(),
                Arrays.stream(passages).map(p -> new FacetInput.Passage(0, p)).toList()), 5, 8000);
    }

    private static ProposedFacets.Item item(FacetKind kind, String value, String evidence) {
        return new ProposedFacets.Item(evidence, kind.code(), value);
    }

    private static Checked check(FacetInput input, ProposedFacets.Item... items) {
        return FacetEvidence.check(List.of(items), input);
    }

    private static List<String> values(Checked checked) {
        return checked.accepted().stream().map(Accepted::value).toList();
    }

    @Test
    void aNumberTheEvidenceDoesNotHoldIsRefused() {
        Checked c = check(input("This manual covers Models 567 and 579."),
                item(FacetKind.MODEL, "579", "This manual covers Models 567 and 579."),
                item(FacetKind.MODEL, "589", "This manual covers Models 567 and 579."));

        assertEquals(List.of("579"), values(c));
        assertEquals("589", c.refused().getFirst().value());
        assertTrue(c.refused().getFirst().reason().contains("589"));
    }

    @Test
    void pagesOfAnIndexEntryAreNoModels() {
        String index = "Towing 34 Transmission 27, 33 Transmission 17";
        Checked c = check(input(index), item(FacetKind.MODEL, "33", "Transmission 27, 33"),
                item(FacetKind.MODEL, "Transmission 27", "Transmission 27, 33"),
                item(FacetKind.COMPONENT, "Transmission 17", "Transmission 17"));

        assertEquals(List.of(), values(c));
        assertTrue(c.refused().stream().allMatch(r -> r.reason().contains("page of an index entry")), c.refused().toString());
    }

    @Test
    void aNumberPrintedAsAModelTooStaysOne() {
        String text = "Engine 320 hp. Models 325, 330 and 337. Axle 330";
        assertEquals(List.of("330"), values(check(input(text), item(FacetKind.MODEL, "330", text))));
        assertEquals(List.of("579"), values(check(input("Peterbilt 579"), item(FacetKind.MODEL, "579", "Peterbilt 579"))));
    }

    @Test
    void aModelNamedByAKindOfPartIsAComponent() {
        String text = "PACCAR's 12-speed automated transmission was designed";
        Checked c = check(input(text), item(FacetKind.MODEL, "12-speed automated transmission", text),
                item(FacetKind.COMPONENT, "12-speed automated transmission", text));

        assertEquals(1, c.accepted().size());
        assertEquals(FacetKind.COMPONENT, c.accepted().getFirst().facet());
    }

    @Test
    void aNumberInsideALongerOneIsNotFound() {
        assertEquals(List.of(), values(check(input("Part 3480 fits all trucks"),
                item(FacetKind.MODEL, "348", "Part 3480 fits all trucks"))));
    }

    @Test
    void aTitlePrintedWithoutSpacesStillBacksItsModels() {
        String title = "MODEL535 ODEL536 MODEL537 ODEL548";
        assertEquals(List.of("535", "536", "537", "548"), values(check(input(title),
                item(FacetKind.MODEL, "Model 535", title), item(FacetKind.MODEL, "536", title),
                item(FacetKind.MODEL, "537", title), item(FacetKind.MODEL, "548", title))));
    }

    @Test
    void evidenceMustBeInTheDocument() {
        Checked c = check(input("OPERATOR'S MANUAL"), item(FacetKind.MODEL, "579", "Covers the Model 579"));

        assertEquals(List.of(), values(c));
        assertEquals("the evidence is not in the document's text", c.refused().getFirst().reason());
    }

    @Test
    void lineBreaksCaseAndTypographyDoNotMatter() {
        assertEquals(List.of("Operator's Manual"), values(check(input("OPERATOR\u2019S\n  MANUAL"),
                item(FacetKind.DOC_TYPE, "Operator's Manual", "Operator's Manual"))));
    }

    @Test
    void gatasOwnLabelsAndCountsAreNotEvidence() {
        FacetInput input = input("Models 330 and 337", "MODELS 330 AND 337");
        assertTrue(input.prompt().contains("(2 times, first on page 1)"), input.prompt());

        Checked c = check(input,
                item(FacetKind.MODEL, "520", "File name: 1637661855_model_520_operators_manual.pdf"),
                item(FacetKind.MODEL, "330", "- \"Models 330 and 337\" (2 times, first on page 1)"),
                item(FacetKind.MODEL, "2", "(2 times, first on page 1)"));

        assertEquals(List.of("520", "330"), values(c));
        assertEquals("1637661855_model_520_operators_manual.pdf", c.accepted().getFirst().evidence());
        assertEquals("Models 330 and 337", c.accepted().get(1).evidence());
    }

    @Test
    void aCodeNeedsItsLettersAndTheMakerMayStandElsewhere() {
        FacetInput input = input("PACCAR engines", "The PX-9 holds 9 quarts");

        assertEquals(List.of("PACCAR PX-9"), values(check(input,
                item(FacetKind.COMPONENT, "PACCAR PX-9", "The PX-9 holds 9 quarts"),
                item(FacetKind.COMPONENT, "PACCAR MX-9", "The PX-9 holds 9 quarts"),
                item(FacetKind.COMPONENT, "Cummins PX-9", "The PX-9 holds 9 quarts"))));
    }

    @Test
    void aValueWithoutANumberIsInTheEvidenceWordForWord() {
        FacetInput input = input("Peterbilt Motors Company", "Eaton Endurant transmission");

        assertEquals(List.of("Peterbilt", "Eaton Endurant"), values(check(input,
                item(FacetKind.MAKE, "Peterbilt", "Peterbilt Motors Company"),
                item(FacetKind.MAKE, "Kenworth", "Peterbilt Motors Company"),
                item(FacetKind.COMPONENT, "Eaton Endurant", "Eaton Endurant transmission"),
                item(FacetKind.COMPONENT, "Eaton Endurant", "transmission"))));
    }

    @Test
    void oneModelUnderSeveralSpellingsIsOneFacetAndAListIsSeveral() {
        String text = "Peterbilt Models 325, 330 and 337";
        Checked c = check(input(text), item(FacetKind.MAKE, "Peterbilt", text),
                item(FacetKind.MODEL, "Models 325, 330 and 337", text),
                item(FacetKind.MODEL, "Peterbilt Model 330", text), item(FacetKind.MODEL, "330", text));

        assertEquals(List.of("Peterbilt", "325", "330", "337"), values(c));
        assertEquals(List.of(), c.refused());
    }

    @Test
    void aYearIsFourDigits() {
        assertEquals(List.of("2017"), values(check(input("Printed 04/2017"),
                item(FacetKind.YEAR, "2017", "Printed 04/2017"), item(FacetKind.YEAR, "04", "Printed 04/2017"))));
    }

    @Test
    void anIncompleteOrUnknownItemIsRefusedNotAnError() {
        Checked c = FacetEvidence.check(List.of(new ProposedFacets.Item(null, "MODEL", "520"),
                new ProposedFacets.Item("x", "ENGINE", "PX-9"), item(FacetKind.MODEL, "Model", "model 520")), input());

        assertEquals(List.of(), values(c));
        assertEquals(3, c.refused().size());
    }
}
