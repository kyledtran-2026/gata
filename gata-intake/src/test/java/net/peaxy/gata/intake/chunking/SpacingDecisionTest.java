package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.WordTest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What is kept of the model's answers, and which words of the readings are offered as project words. */
class SpacingDecisionTest {

    private static final List<SpacingJudge.Item> BATCH = List.of(
            new SpacingJudge.Item(1, "on u nd erbody pa rts", "", ""),
            new SpacingJudge.Item(2, "the i nte raxl e d iffe re n ti a l", "", ""),
            new SpacingJudge.Item(3, "a M e ri to r axl e", "", ""),
            new SpacingJudge.Item(4, "u nve nti l ated a rea", "", ""));

    private static SpacingPrompt.Answers answers(SpacingPrompt.Answer... a) {
        return new SpacingPrompt.Answers(List.of(a));
    }

    @Test
    void readingsThatChangeOnlySpacesAreKept() {
        SpacingJudge.Readings r = SpacingJudge.accepted(answers(
                new SpacingPrompt.Answer(1, "on underbody parts"),
                new SpacingPrompt.Answer(2, "the interaxle differential"),
                new SpacingPrompt.Answer(3, "a Meritor axle"),
                new SpacingPrompt.Answer(4, "")), BATCH);

        assertEquals(Map.of(1, "on underbody parts", 2, "the interaxle differential", 3, "a Meritor axle"), r.readings());
        assertEquals(List.of(4), r.unsure());
        assertTrue(r.refused().isEmpty());
    }

    @Test
    void aReadingThatChangesALetterIsRefused() {
        SpacingJudge.Readings r = SpacingJudge.accepted(answers(
                new SpacingPrompt.Answer(1, "on the underbody parts"),
                new SpacingPrompt.Answer(3, "a meritor axle"),
                new SpacingPrompt.Answer(4, "unventilated area.")), BATCH);

        assertTrue(r.readings().isEmpty());
        assertEquals(List.of(1, 3, 4), r.refused());
        assertEquals(List.of(2), r.unsure(), "no answer");
    }

    @Test
    void unknownIdsSecondAnswersAndTheClauseItselfAreNoReading() {
        SpacingJudge.Readings r = SpacingJudge.accepted(answers(
                new SpacingPrompt.Answer(9, "x"),
                new SpacingPrompt.Answer(1, "on u nd erbody  pa rts"),
                new SpacingPrompt.Answer(1, "on underbody parts"),
                new SpacingPrompt.Answer(null, "a Meritor axle")), BATCH);

        assertTrue(r.readings().isEmpty(), "the first answer for 1 repeats the clause");
        assertEquals(List.of(1, 2, 3, 4), r.unsure());
        assertTrue(SpacingJudge.accepted(null, BATCH).readings().isEmpty());
    }

    @Test
    void wordsNoDictionaryKnowsAreOfferedOnceEach() {
        WordTest known = new WordTest(w -> Set.of("on", "parts", "the", "differential", "axle", "a", "area", "and")
                .contains(w.toLowerCase()), Set.of(), Set.of());

        List<SpacingDecisionService.WordCandidate> c = SpacingDecisionService.candidates(List.of(
                "on underbody parts", "the interaxle differential and the interaxle", "a Meritor axle", "the ABS area"),
                known);

        assertEquals(List.of(new SpacingDecisionService.WordCandidate("interaxle", 1),
                new SpacingDecisionService.WordCandidate("meritor", 1),
                new SpacingDecisionService.WordCandidate("underbody", 1)), c);
    }
}
