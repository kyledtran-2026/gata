package net.peaxy.gata.intake.context;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The checks on a context line. */
class ContextPromptTest {

    private static final String HEADER = "SG818-SZ-MMM-030 Platform Maintenance\nCHAPTER 6 > 6-4.3 PME Installation";
    private static final String OPENING = "Install the PME on the LS4 platform as follows.";
    private static final String TEXT = "8. Align the hinge. 9. Install four bolts. 14. Torque to 35 lb-in.";

    private static String clean(String answer, String[] problem) {
        return ContextPrompt.clean(answer, HEADER, OPENING, TEXT, problem);
    }

    @Test
    void aGoodLineIsTidied() {
        String[] problem = new String[1];
        assertEquals("Steps 8 to 14 of installing the PME on the LS4 platform.",
                clean("  \"Steps 8 to 14 of installing the PME\n on the LS4 platform.\" ", problem));
    }

    @Test
    void aNumberThePassageDoesNotHaveIsRejected() {
        String[] problem = new String[1];
        assertNull(clean("Steps 8 to 14 of installing the PME, torqued to 40 lb-in.", problem));
        assertTrue(problem[0].contains("40"), problem[0]);
        assertNull(clean("Steps 1 to 14 of installing the PME on the platform.", problem)); // "1" is only in "14"
    }

    @Test
    void numbersFromTheHeadingAndOpeningAreAllowed() {
        String[] problem = new String[1];
        assertEquals("Part of 6-4.3, installing the PME on the LS4 platform (SG818-SZ-MMM-030).",
                clean("Part of 6-4.3, installing the PME on the LS4 platform (SG818-SZ-MMM-030).", problem), problem[0]);
    }

    @Test
    void tooShortOrTooLongIsRejected() {
        String[] problem = new String[1];
        assertNull(clean("PME steps.", problem));
        assertNull(clean("x".repeat(ContextPrompt.MAX_CHARS + 1), problem));
        assertNull(ContextPrompt.clean(null, HEADER, OPENING, TEXT, problem));
    }

    @Test
    void theUserMessageSaysWhenThePassageOpensTheSection() {
        assertTrue(ContextPrompt.user(HEADER, null, TEXT).contains("(the passage opens the section)"));
        assertTrue(ContextPrompt.user(HEADER, OPENING, TEXT).contains(OPENING));
    }

    @Test
    void theSchemaBoundsTheLine() {
        @SuppressWarnings("unchecked")
        Map<String, Object> context = (Map<String, Object>) ((Map<String, Object>) ContextPrompt.schema().schema()
                .get("properties")).get("context");
        assertEquals(ContextPrompt.MAX_CHARS, context.get("maxLength"));
        assertEquals(12, ContextPrompt.VERSION.length());
        assertEquals(List.of("context"), ContextPrompt.schema().schema().get("required"));
    }
}
