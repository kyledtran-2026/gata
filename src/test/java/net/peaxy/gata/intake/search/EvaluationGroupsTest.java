package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.search.EvaluationService.GroupSummary;
import net.peaxy.gata.intake.search.EvaluationService.Setting;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.intake.search.EvaluationSet.Question;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Per-group scores: the same ranks as the overall summary, split by each question's group. */
class EvaluationGroupsTest {

    private static final Expect EXPECT = new Expect(null, null, List.of("x"), null);
    private static final Setting KEYWORD = Setting.of(SearchMode.KEYWORD, 0, 0);
    private static final Setting HYBRID = Setting.of(SearchMode.HYBRID, 0.9, 10);

    private static Question q(String id, String group) {
        return new Question(id, "question " + id, group, EXPECT);
    }

    @Test
    void noGroupsMeansNoGroupSummaries() {
        List<Question> questions = List.of(q("a", null), q("b", " "));
        assertNull(questions.get(1).group(), "a blank group is no group");
        assertEquals(List.of(), EvaluationService.groups(questions, List.of(KEYWORD),
                Map.of("KEYWORD", List.of(1, 0)), 20));
    }

    @Test
    void ranksAreSplitByGroupInOrderOfAppearanceWithUngroupedLast() {
        List<Question> questions = List.of(q("p1", null), q("s1", "sheet"), q("m1", "md"), q("s2", "sheet"),
                q("p2", null));
        // Per setting, one rank per question in question order (0 = not found).
        Map<String, List<Integer>> ranks = Map.of(
                "KEYWORD", List.of(1, 1, 0, 2, 4),
                "HYBRID w0.9 q10", List.of(2, 6, 1, 1, 0));

        List<GroupSummary> groups = EvaluationService.groups(questions, List.of(KEYWORD, HYBRID), ranks, 20);

        assertEquals(List.of("sheet", "md", EvaluationService.UNGROUPED), groups.stream().map(GroupSummary::group).toList());
        GroupSummary sheet = groups.getFirst();
        assertEquals(2, sheet.questions());
        assertEquals(List.of("KEYWORD", "HYBRID w0.9 q10"),
                sheet.summary().stream().map(s -> s.setting().name()).toList());
        // Sheet keyword ranks 1 and 2: both within 5, MRR (1 + 1/2) / 2.
        ModeSummary keyword = sheet.summary().getFirst().scores();
        assertEquals(1.0, keyword.hitRate().get("@5"));
        assertEquals(0.75, keyword.mrr());
        // Sheet hybrid ranks 6 and 1: one of two within 5.
        assertEquals(0.5, sheet.summary().get(1).scores().hitRate().get("@5"));
        // The ungrouped PDF questions: hybrid ranks 2 and 0, one missed.
        GroupSummary pdf = groups.get(2);
        assertEquals(2, pdf.questions());
        assertEquals(1, pdf.summary().get(1).scores().missed());
    }

    @Test
    void groupsSumToTheOverallQuestionCount() {
        List<Question> questions = List.of(q("a", "md"), q("b", "txt"), q("c", null));
        List<GroupSummary> groups = EvaluationService.groups(questions, List.of(KEYWORD),
                Map.of("KEYWORD", List.of(1, 3, 0)), 20);
        assertEquals(3, groups.stream().mapToInt(GroupSummary::questions).sum());
    }

    @Test
    void validateKeepsTheGroupAndRejectsTheReservedName() {
        EvaluationSet set = new EvaluationSet(null, null, null, null, null,
                List.of(new Question(null, "What is 7552214?", " sheet ", EXPECT)));
        Question valid = EvaluationService.validate(set).getFirst();
        assertEquals("q1", valid.id());
        assertEquals("sheet", valid.group());

        EvaluationSet reserved = new EvaluationSet(null, null, null, null, null,
                List.of(new Question("x", "What?", EvaluationService.UNGROUPED, EXPECT)));
        SearchException.Invalid e = assertThrows(SearchException.Invalid.class,
                () -> EvaluationService.validate(reserved));
        assertTrue(e.getMessage().contains("reserved group"));
    }
}
