package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Definitions of acronyms in the Peterbilt Trucks operator's manuals, in text and in tables. */
class AcronymHarvesterTest {

    private static List<String> pairs(String text) {
        return AcronymHarvester.inText(text, 7).stream().map(d -> d.shortForm() + " = " + d.longForm()).toList();
    }

    @Test
    void aLongFormBeforeItsShortForm() {
        assertEquals(List.of("DPF = Diesel Particulate Filter", "SCR = Selective Catalyst Reduction"),
                pairs("This vehicle has an exhaust After-Treatment System, which consists of a Diesel Particulate "
                        + "Filter (DPF), Selective Catalyst Reduction (SCR), Regeneration Switch and warning lamps."));
        assertEquals(List.of("ESC = Electronic Stability Control"),
                pairs("The Electronic Stability Control (ESC) system reduces the throttle."));
        assertEquals(List.of("ABS = Anti-lock Braking System"), pairs("Your Anti-lock Braking System (ABS) is on."));
    }

    @Test
    void aShortFormBeforeItsLongForm() {
        assertEquals(List.of("DEF = Diesel Exhaust Fluid"), pairs("Fill the DEF (Diesel Exhaust Fluid) tank."));
    }

    @Test
    void wordsThatDoNotSpellTheShortFormAreNoDefinition() {
        // No word of "the brakes" starts with A; "(if equipped)" is no short form.
        assertTrue(pairs("Apply the brakes (ABS) firmly.").isEmpty());
        assertTrue(pairs("Use the trailer ABS (if equipped).").isEmpty());
    }

    @Test
    void unitsLabelsNumeralsAndWordsAreNoShortForms() {
        assertFalse(AcronymHarvester.shortForm("kPa"));
        assertFalse(AcronymHarvester.shortForm("psi"));
        assertFalse(AcronymHarvester.shortForm("A"));
        assertFalse(AcronymHarvester.shortForm("A1"));
        assertFalse(AcronymHarvester.shortForm("3"));
        assertFalse(AcronymHarvester.shortForm("IV"));
        assertFalse(AcronymHarvester.shortForm("Note"));
        assertFalse(AcronymHarvester.shortForm("see page 3-4"));
        assertTrue(AcronymHarvester.shortForm("DPF"));
        assertTrue(AcronymHarvester.shortForm("PTO"));
        assertTrue(AcronymHarvester.shortForm("U.S."));
        assertTrue(pairs("Pressure of 40 kilopascals (kPa) and 3,000 pounds (lbs).").isEmpty());
        assertTrue(pairs("Press the switch (A) and hold.").isEmpty());
    }

    @Test
    void theLongFormStopsAtTheSentence() {
        assertEquals(List.of("PTO = Power Take-off"), pairs("Stop the engine. Power Take-off (PTO) controls are on the dash."));
        assertNull(AcronymHarvester.longForm("RPM", "the engine speed"));
    }

    @Test
    void anAbbreviationTable() {
        HtmlTable grid = HtmlTable.of(List.of(
                List.of("Abbreviation", "Meaning"),
                List.of("ATC", "Automatic Traction Control"),
                List.of("RKE", "Remote Keyless Entry"),
                List.of("TPMS", "Tire Pressure Monitoring System"),
                List.of("GCW", "Gross Combination Weight")));
        Unit.Table table = new Unit.Table(Caption.parse(""), "", grid,
                List.of(new Unit.TablePart(new ElementRef(3, 41, null), null, Unit.TablePart.Status.EXTRACTED, grid)));

        List<AcronymHarvester.Definition> rows = AcronymHarvester.inTable(table);

        assertEquals(List.of("ATC", "RKE", "TPMS", "GCW"), rows.stream().map(AcronymHarvester.Definition::shortForm).toList());
        assertEquals("Tire Pressure Monitoring System", rows.get(2).longForm());
        assertTrue(rows.stream().allMatch(d -> d.source() == AcronymHarvester.Source.TABLE && d.elementIndex() == 41));
    }

    @Test
    void aTableOfValuesIsNoGlossary() {
        HtmlTable grid = HtmlTable.of(List.of(
                List.of("Item", "Torque"),
                List.of("Lug nuts", "450-500 lb-ft"),
                List.of("Clamps", "55-75 lb-in")));
        Unit.Table table = new Unit.Table(Caption.parse(""), "", grid,
                List.of(new Unit.TablePart(new ElementRef(0, 1, null), null, Unit.TablePart.Status.EXTRACTED, grid)));

        assertTrue(AcronymHarvester.inTable(table).isEmpty());
    }

    @Test
    void aDocumentsTermsCountEachDefinitionOnce() {
        Section root = new Section(SectionKind.ROOT, null, "Diesel Exhaust Fluid (DEF)", 0, false, List.of(
                new Unit.Prose("Fill with Diesel Exhaust Fluid (DEF) only.", List.of(new ElementRef(0, 4, null))),
                new Unit.Prose("Use diesel exhaust fluid (DEF) meeting ISO 22241.", List.of(new ElementRef(0, 9, null)))),
                List.of());

        List<AcronymHarvester.Term> terms = AcronymHarvester.harvest(root);

        assertEquals(1, terms.size());
        AcronymHarvester.Term def = terms.getFirst();
        assertEquals("DEF", def.shortForm());
        assertEquals("Diesel Exhaust Fluid", def.longForm());
        assertEquals("diesel exhaust fluid", def.longFormKey());
        assertEquals(3, def.occurrences());
        assertEquals(-1, def.firstElementIndex(), "first defined in the section title");
        assertEquals(AcronymHarvester.Source.TEXT, def.source());
    }
}
