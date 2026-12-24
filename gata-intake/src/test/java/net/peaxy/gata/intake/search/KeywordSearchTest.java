package net.peaxy.gata.intake.search;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a query's text asks for; the search itself is tested by the repositories' integration tests. */
class KeywordSearchTest {

    @Test
    void aQuestionRequiresNothing() {
        String question = "How do I check the oil level (cold) on a Model 579?";

        assertEquals(new KeywordSearch(question, ""), KeywordSearch.of(question));
    }

    @Test
    void phrasesAreRequiredAndStillCountAsWords() {
        assertEquals(new KeywordSearch("torque for \"drain plug\"", "\"drain plug\""),
                KeywordSearch.of("torque for \"drain plug\""));
        assertEquals("\"$1 plug\"", KeywordSearch.of("\"$1 plug\"").words(), "a dollar sign is text");
    }

    @Test
    void exclusionsAreRequiredAndAreNoWords() {
        KeywordSearch q = KeywordSearch.of("oil filter -fuel (-\"air dryer\")");

        assertEquals("-fuel -\"air dryer\"", q.required());
        assertTrue(q.words().startsWith("oil filter"));
        assertTrue(!q.words().contains("fuel") && !q.words().contains("dryer"), q.words());
    }

    @Test
    void inchMarksHyphensAndSignsAreNotOperators() {
        for (String text : new String[]{"3/8\" and 1/2\" bolts", "35 lb-in torque", "start below -40 degrees",
                "PX-9 oil - how much", "part MS51957-28"}) {
            assertEquals(new KeywordSearch(text, ""), KeywordSearch.of(text));
        }
    }

    @Test
    void bothIndexesAreSearchedWithOneStatement() {
        String live = KeywordSearch.sql(ChunkSearchRepository.KEYWORD_ROWS);
        String baseline = KeywordSearch.sql(BaselineSearchRepository.KEYWORD_ROWS);

        assertEquals(live.replace(ChunkSearchRepository.KEYWORD_ROWS, "ROWS"),
                baseline.replace(BaselineSearchRepository.KEYWORD_ROWS, "ROWS"));
    }
}
