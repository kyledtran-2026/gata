package net.peaxy.gata.intake.chunking;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The split-word question to the chat model, and what is accepted from its answer. */
class SplitWordPromptTest {

    @Test
    void theSnippetCentresOnTheFormAndCutsAtSpaces() {
        String text = "Before starting, drain the reservoir completely. Then disconnect the HYDRAU- LIC line at the "
                + "pump outlet and cap both ends to keep dirt out of the system.";

        String s = SplitWordPrompt.snippet(text, "hydrau-lic", 60);

        assertTrue(s.contains("HYDRAU- LIC"), s);
        assertTrue(s.startsWith("...") && s.endsWith("..."), s);
        assertTrue(s.length() <= 60 + 6 + 20, s); // width, the dots, and the rest of a word at each end
        assertEquals("the HYDRAU-LIC line", SplitWordPrompt.snippet("the HYDRAU-LIC line", "hydrau-lic", 200));
    }

    @Test
    void aFormInsideALongerTokenIsNotAnOccurrence() {
        assertNull(SplitWordPrompt.snippet("see PRE-HYDRAU-LIC-X and MS-HYDRAU-LIC", "hydrau-lic", 80));
    }

    @Test
    void theUserMessageListsEveryItemWithItsEvidence() {
        String user = SplitWordPrompt.user(List.of(
                new SplitWordJudge.Item(1, "HYDRAU-LIC", "HYDRAULIC", 2, 0, List.of("the HYDRAU-LIC line")),
                new SplitWordJudge.Item(2, "re-cover", "recover", 1, 14, List.of("a", "b", "c", "d"))));

        assertTrue(user.contains("1. HYDRAU-LIC  (joined: HYDRAULIC)"), user);
        assertTrue(user.contains("printed with the hyphen 2 times; joined spelling 0 times"), user);
        assertTrue(user.contains("printed with the hyphen 1 time; joined spelling 14 times"), user);
        assertTrue(user.contains("- \"the HYDRAU-LIC line\""), user);
        assertTrue(!user.contains("\"d\""), "at most three sentences per form");
    }

    @Test
    void theSchemaAsksForExactlyOneAnswerPerItem() {
        @SuppressWarnings("unchecked")
        Map<String, Object> answers = (Map<String, Object>) ((Map<String, Object>) SplitWordPrompt.schema(7).schema()
                .get("properties")).get("answers");
        assertEquals(7, answers.get("minItems"));
        assertEquals(7, answers.get("maxItems"));
        assertEquals(12, SplitWordPrompt.VERSION.length());
    }

    @Test
    void onlyAnswersForItemsOfTheBatchAreAccepted() {
        List<SplitWordJudge.Item> items = List.of(
                new SplitWordJudge.Item(1, "a-b", "ab", 1, 0, List.of()),
                new SplitWordJudge.Item(2, "c-d", "cd", 1, 0, List.of()),
                new SplitWordJudge.Item(3, "e-f", "ef", 1, 0, List.of()));
        SplitWordPrompt.Answers answers = new SplitWordPrompt.Answers(Arrays.asList(
                new SplitWordPrompt.Answer(1, true),
                new SplitWordPrompt.Answer(1, false),   // second answer for item 1: ignored
                new SplitWordPrompt.Answer(9, true),    // no such item
                new SplitWordPrompt.Answer(2, null),    // no verdict
                null));

        Map<Integer, Boolean> accepted = SplitWordJudge.accepted(answers, items);

        assertEquals(Map.of(1, true), accepted);
        assertTrue(SplitWordJudge.accepted(null, items).isEmpty());
    }

    @Test
    void aFormKeyIsNormalizedOrRejected() {
        assertEquals("hydrau-lic", SplitWordDecisionService.formKey(" HYDRAU- LIC "));
        assertEquals("stätor-ring", SplitWordDecisionService.formKey("STÄTOR-RING"));
        assertThrows(ResponseStatusException.class, () -> SplitWordDecisionService.formKey("MS51957-28"));
        assertThrows(ResponseStatusException.class, () -> SplitWordDecisionService.formKey("o-ring"));
        assertThrows(ResponseStatusException.class, () -> SplitWordDecisionService.formKey("point-to-point"));
    }
}
