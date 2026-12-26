package net.peaxy.gata.core.search;

import net.peaxy.gata.core.search.Glossary.Expansion;
import net.peaxy.gata.core.search.Glossary.Match;
import net.peaxy.gata.core.search.Glossary.Term;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlossaryTest {

    private static final Term DPF = new Term("DPF", List.of("Diesel Particulate Filter"));
    private static final Term ABS = new Term("ABS", List.of("Anti-lock Brake System", "Antilock Braking System"));
    private static final Term CAN = new Term("CAN", List.of("Controller Area Network"));
    private static final List<Term> TERMS = List.of(ABS, CAN, DPF);

    @Test
    void anAbbreviationIsTakenOutOfTheWords() {
        Expansion e = Glossary.expand("When is the DPF cleaned?", TERMS);

        assertEquals(List.of(new Match("DPF", DPF.longForms(), "DPF")), e.matches());
        assertFalse(e.words().contains("DPF"));
        assertTrue(e.words().contains("cleaned"));
        assertEquals("DPF", Glossary.expand("DPF", TERMS).matches().getFirst().matched(), "nothing but the abbreviation");
    }

    @Test
    void peopleTypeItInLowerCaseAndInThePlural() {
        assertEquals("dpf", Glossary.expand("clean the dpf", TERMS).matches().getFirst().matched());
        assertEquals("DPFs", Glossary.expand("trucks with two DPFs", TERMS).matches().getFirst().matched());
    }

    @Test
    void anOrdinaryWordCountsOnlyAsPrinted() {
        assertEquals(List.of(), Glossary.expand("Can I tow it, or can it be driven?", TERMS).matches());
        assertEquals("CAN", Glossary.expand("a CAN bus fault", TERMS).matches().getFirst().matched());
    }

    @Test
    void theLongFormIsFoundAndItsWordsStay() {
        String query = "Where is the diesel particulate filters light?";
        Expansion e = Glossary.expand(query, TERMS);

        assertEquals("diesel particulate filters", e.matches().getFirst().matched());
        assertEquals(query, e.words());
        assertEquals("ABS", Glossary.expand("anti lock brake system lamp", TERMS).matches().getFirst().shortForm());
        assertEquals("ABS", Glossary.expand("antilock braking system lamp", TERMS).matches().getFirst().shortForm());
    }

    @Test
    void bothFormsAreOneMatch() {
        assertEquals(1, Glossary.expand("diesel particulate filter (DPF)", TERMS).matches().size());
    }

    @Test
    void partsOfWordsAndNamesAreNotAbbreviations() {
        for (String query : List.of("the absorber", "part DPF20", "XDPF", "diesel filter", "particulate filter")) {
            Expansion e = Glossary.expand(query, TERMS);
            assertEquals(List.of(), e.matches(), query);
            assertEquals(query, e.words());
        }
    }

    @Test
    void anAbbreviationFoundIsNoLongerACode() {
        Term regen = new Term("FDCS", List.of("Fire Detection System"));
        Expansion e = Glossary.expand("FDCS part MS51957-28", List.of(regen));

        assertEquals(List.of("MS51957-28"), e.without(QueryCodes.of("FDCS part MS51957-28")));
    }

    @Test
    void aQueryIsExpandedAFewTimesOnly() {
        List<Term> many = IntStream.range(0, 9).mapToObj(i -> new Term("AB" + i, List.of("Long " + i))).toList();
        assertEquals(Glossary.MAX_MATCHES, Glossary.expand("AB0 AB1 AB2 AB3 AB4 AB5", many).matches().size());
    }
}
