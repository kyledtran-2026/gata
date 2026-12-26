package net.peaxy.gata.core.search;

import net.peaxy.gata.core.search.Duplicates.Merged;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DuplicatesTest {

    private record Passage(String document, String text) {
    }

    private static final Passage A = new Passage("axle.pdf", "Check the kingpin.");
    private static final Passage B = new Passage("579.pdf", "Fill the tank.");
    private static final Passage COPY = new Passage("axle-2018.pdf", " Check  the\nkingpin. ");

    @Test
    void theBestCopyStandsForAllAtItsPlace() {
        assertEquals(List.of(new Merged<>(A, List.of(COPY)), new Merged<>(B, List.of())),
                Duplicates.merge(List.of(A, B, COPY), Passage::text, p -> false));
    }

    @Test
    void aPreferredCopyIsShownWithoutLosingThePlace() {
        assertEquals(List.of(new Merged<>(COPY, List.of(A)), new Merged<>(B, List.of())),
                Duplicates.merge(List.of(A, B, COPY), Passage::text, p -> p.document().equals("axle-2018.pdf")));
    }

    @Test
    void anotherNumberIsAnotherText() {
        Passage other = new Passage("x.pdf", "Check the kingpin 2.");
        assertEquals(2, Duplicates.merge(List.of(A, other), Passage::text, p -> true).size());
        assertEquals(List.of(), Duplicates.merge(List.<Passage>of(), Passage::text, p -> true));
    }
}
