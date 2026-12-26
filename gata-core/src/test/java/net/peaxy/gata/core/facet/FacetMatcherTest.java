package net.peaxy.gata.core.facet;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Queries as technicians type them, against the kinds of manuals a truck project holds. */
class FacetMatcherTest {

    private static final Map<UUID, String> NAMES = new TreeMap<>();
    private static final UUID M579 = document("579");
    private static final UUID M520 = document("520");
    private static final UUID MEDIUM = document("medium");
    private static final UUID CONVENTIONAL_2017 = document("conventional2017");
    private static final UUID CONVENTIONAL = document("conventional");
    private static final UUID PX7 = document("px7");
    private static final UUID PX9 = document("px9");
    private static final UUID STEER = document("steer");
    private static final UUID TRANSMISSION = document("transmission");
    private static final int SEARCHED = 15;

    private static final List<DocumentFacet> FACETS = List.of(
            facet(M579, FacetKind.MAKE, "Peterbilt"), facet(M579, FacetKind.MODEL, "579"), facet(M579, FacetKind.MODEL, "567"),
            facet(M520, FacetKind.MAKE, "Peterbilt"), facet(M520, FacetKind.MODEL, "520"),
            facet(MEDIUM, FacetKind.MAKE, "Peterbilt"), facet(MEDIUM, FacetKind.MODEL, "325"),
            facet(MEDIUM, FacetKind.MODEL, "330"), facet(MEDIUM, FacetKind.MODEL, "337"), facet(MEDIUM, FacetKind.MODEL, "348"),
            facet(CONVENTIONAL_2017, FacetKind.MAKE, "Peterbilt"), facet(CONVENTIONAL_2017, FacetKind.MODEL, "Conventional"),
            facet(CONVENTIONAL_2017, FacetKind.YEAR, "2017"),
            facet(CONVENTIONAL, FacetKind.MAKE, "Peterbilt"), facet(CONVENTIONAL, FacetKind.MODEL, "Conventional"),
            facet(CONVENTIONAL, FacetKind.YEAR, "2012"),
            facet(PX7, FacetKind.MAKE, "PACCAR"), facet(PX7, FacetKind.COMPONENT, "PACCAR PX-7", "PX-7", "PX7", "PX 7"),
            facet(PX9, FacetKind.MAKE, "PACCAR"), facet(PX9, FacetKind.COMPONENT, "PACCAR PX-9", "PX-9", "PX9", "PX 9"),
            facet(STEER, FacetKind.MAKE, "PACCAR"), facet(STEER, FacetKind.COMPONENT, "PACCAR Steer Axle"),
            facet(TRANSMISSION, FacetKind.MAKE, "PACCAR"),
            facet(TRANSMISSION, FacetKind.COMPONENT, "PACCAR Automated Transmission"));

    private static UUID document(String name) {
        UUID id = UUID.nameUUIDFromBytes(name.getBytes());
        NAMES.put(id, name);
        return id;
    }

    private static DocumentFacet facet(UUID document, FacetKind kind, String value, String... aliases) {
        return new DocumentFacet(document, kind, value, List.of(aliases));
    }

    private static void selects(String query, UUID... documents) {
        Set<String> expected = new TreeSet<>(Arrays.stream(documents).map(NAMES::get).toList());
        Set<String> actual = new TreeSet<>(FacetMatcher.match(query, FACETS, SEARCHED).documents().stream().map(NAMES::get).toList());
        assertEquals(expected, actual, query);
    }

    @Test
    void aModelBesideItsMakeSelectsItsManual() {
        selects("I lost air on my Peterbilt 579 and it won't move.", M579);
        selects("How do I tilt the cab on a Peterbilt Model 520?", M520);
        selects("How do I get to the batteries on a Peterbilt 325, 330, 337 or 348?", MEDIUM);
        selects("What is the tire pressure for a 579 from PETERBILT?", M579);
    }

    @Test
    void aBareNumberNeedsACue() {
        selects("the 579 won't start", M579);
        selects("oil change on model 520", M520);
        selects("MODEL535 or MODEL520 fuse box", M520);
        selects("difference between my 567 and 520", M579, M520);
        selects("579 won't start");
        selects("does it idle at 520");
    }

    @Test
    void quantitiesPlacesAndPartsOfOtherNumbersAreNoModels() {
        for (String query : List.of("Peterbilt wheel nuts at 520 lb-ft", "Peterbilt boost of 330 kPa", "the 520 rpm idle, Peterbilt",
                "Peterbilt manual page 330", "Peterbilt pages 330 and 337", "Peterbilt part number 520", "Peterbilt at 330\u00B0F",
                "Peterbilt 1520", "Peterbilt T520", "Peterbilt 520A", "Peterbilt 3432-520", "Peterbilt 520-3432",
                "Peterbilt 520.5", "Peterbilt 1,520 parts", "Peterbilt costs $520", "Peterbilt, 330 in-lb")) {
            selects(query);
        }
        selects("Peterbilt 579: tighten to 520 lb-ft", M579);
    }

    @Test
    void codesAreFoundInEverySpelling() {
        for (String query : List.of("PACCAR PX-9 coolant", "px9 coolant", "PX 9 coolant", "the PX\u20119's fuel filter")) {
            selects(query, PX9);
        }
        selects("PX-90 coolant");
        selects("PX-7 in my 579", PX7, M579);
    }

    @Test
    void aNameMayHaveOtherWordsBetweenItsOwn() {
        selects("grease the kingpins on a PACCAR 20k steer axle", STEER);
        selects("oil in the PACCAR 12-speed automated transmission", TRANSMISSION);
        selects("PACCAR steer axles", STEER);
        DocumentFacet plural = facet(TRANSMISSION, FacetKind.COMPONENT, "PACCAR TRANSMISSIONS");
        assertEquals(Set.of(TRANSMISSION), FacetMatcher.match("oil in the PACCAR 12-speed automated transmission",
                List.of(plural), SEARCHED).documents(), "\"12-speed\" is one word between");
        assertEquals(Set.of(), FacetMatcher.match("PACCAR engine with a worn old transmission", List.of(plural), SEARCHED).documents());
        selects("I have a PACCAR. The steer axle leaks");
        selects("the steer axle of my truck");
    }

    @Test
    void anOrdinaryWordNeedsTheMake() {
        selects("mirror heat on a Peterbilt conventional", CONVENTIONAL, CONVENTIONAL_2017);
        selects("the conventional way to bleed brakes");
    }

    @Test
    void aYearNarrowsButNeverEmpties() {
        selects("mirror heat in a 2017 Peterbilt conventional", CONVENTIONAL_2017);
        selects("mirror heat in a 2015 Peterbilt conventional", CONVENTIONAL, CONVENTIONAL_2017);
        selects("2017 Peterbilt 579", M579);
        selects("trucks of 2017");
    }

    @Test
    void theMakeAloneSelectsNothing() {
        assertEquals(FacetScope.NONE, FacetMatcher.match("Peterbilt oil change", FACETS, SEARCHED));
        assertEquals(FacetScope.NONE, FacetMatcher.match("", FACETS, SEARCHED));
    }

    @Test
    void anotherMakersNumberIsNotTheProjects() {
        selects("Kenworth 520 oil change");
    }

    @Test
    void aScopeOfMostDocumentsIsDroppedAndStillExplained() {
        FacetScope scope = FacetMatcher.match("Peterbilt 579 or 520", FACETS, 3);

        assertTrue(scope.isEmpty());
        assertEquals(List.of("579", "520"), scope.matches().stream().map(FacetScope.Match::value).toList());
        assertEquals(Set.of(M579, M520), FacetMatcher.match("Peterbilt 579 or 520", FACETS, 4).documents());
    }

    @Test
    void aValueSeveralDocumentsShareIsOneMatch() {
        FacetScope scope = FacetMatcher.match("Peterbilt conventional", FACETS, SEARCHED);

        assertEquals(1, scope.matches().size());
        assertEquals(Set.of(CONVENTIONAL, CONVENTIONAL_2017), scope.matches().getFirst().documents());
        assertEquals("conventional", scope.matches().getFirst().matchedText());
    }
}
