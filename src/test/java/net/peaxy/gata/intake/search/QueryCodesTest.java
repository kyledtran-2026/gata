package net.peaxy.gata.intake.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Codes in the questions people ask of manuals and parts lists. */
class QueryCodesTest {

    @Test
    void lettersWithDigitsAndJoinedNumbersAreCodes() {
        assertEquals(List.of("MS51957-28"), QueryCodes.of("Which bolts are MS51957-28?"));
        assertEquals(List.of("6-4.3"), QueryCodes.of("What does paragraph 6-4.3 say?"));
        assertEquals(List.of("M83248/1-228"), QueryCodes.of("How many M83248/1-228 packings are needed?"));
        assertEquals(List.of("FDCS"), QueryCodes.of("Where is the FDCS panel?"));
    }

    @Test
    void longDigitRunsAreCodes() {
        assertEquals(List.of("7552214"), QueryCodes.of("What is part number 7552214?"));
        assertEquals(List.of("004512"), QueryCodes.of("Which gage is 004512"));
        assertEquals(List.of("5305009846210"), QueryCodes.of("NSN 5305009846210 description"));
    }

    @Test
    void shortNumbersAreNotCodes() {
        assertEquals(List.of(), QueryCodes.of("What is the rated pressure, 3000 psi or 2500?"));
        assertEquals(List.of(), QueryCodes.of("Prices for 2026"));
        assertFalse(QueryCodes.isCode("1234"));
        assertTrue(QueryCodes.isCode("12345"));
    }

    @Test
    void codesAreKeptOnceInOrderAndCapped() {
        assertEquals(List.of("7552214", "HP-200-SK"), QueryCodes.of("7552214 or HP-200-SK or 7552214?"));
        String many = "11111 22222 33333 44444 55555 66666 77777 88888 99999";
        assertEquals(QueryCodes.MAX_CODES, QueryCodes.of(many).size());
    }

    @Test
    void likePatternsEscapeWildcards() {
        assertEquals("%7552214%", QueryCodes.likePattern("7552214"));
        assertEquals("%A\\_B\\%%", QueryCodes.likePattern("A_B%"));
    }
}
