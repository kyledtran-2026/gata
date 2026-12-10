package local.kdt.gata.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QueryCodesTest {

    @Test
    void findsPartNumbersSectionsAndAcronyms() {
        assertEquals(List.of("MS51957-28", "6-4.3", "FDCS"),
                QueryCodes.of("Which screw is MS51957-28 in section 6-4.3 of the FDCS manual?"));
    }

    @Test
    void ignoresPlainWordsNumbersAndShortTokens() {
        assertEquals(List.of(), QueryCodes.of("How many bolts hold the 2 covers on the Pump?"));
        assertEquals(List.of(), QueryCodes.of("Is it OK to use A1 here"));
    }

    @Test
    void keepsLetterDigitMixesAndDropsTrailingPunctuation() {
        assertEquals(List.of("AN960C10L", "7A20520"), QueryCodes.of("washer AN960C10L, or 7A20520."));
    }

    @Test
    void returnsEachCodeOnceAndAtMostEight() {
        assertEquals(List.of("M8-1.25"), QueryCodes.of("M8-1.25 vs M8-1.25"));
        String many = "A1B A2B A3B A4B A5B A6B A7B A8B A9B A10B";
        assertEquals(QueryCodes.MAX_CODES, QueryCodes.of(many).size());
    }

    @Test
    void escapesLikePatternCharacters() {
        assertEquals("%50\\%\\_A\\\\B%", QueryCodes.likePattern("50%_A\\B"));
        assertEquals("%MS51957-28%", QueryCodes.likePattern("MS51957-28"));
    }
}
