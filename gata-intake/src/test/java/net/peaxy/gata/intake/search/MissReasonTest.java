package net.peaxy.gata.intake.search;

import net.peaxy.gata.intake.search.EvaluationService.MissSummary;
import net.peaxy.gata.intake.search.EvaluationService.QuestionReport;
import net.peaxy.gata.intake.search.EvaluationService.Setting;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.core.search.SearchMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.search.MissReason.DOCUMENT;
import static net.peaxy.gata.intake.search.MissReason.NONE;
import static net.peaxy.gata.intake.search.MissReason.PASSAGE;
import static net.peaxy.gata.intake.search.MissReason.RANKING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Which reason applies, and how the reasons are counted. */
class MissReasonTest {

    private static final Setting VECTOR = Setting.of(SearchMode.VECTOR, 0, 10);
    private static final Setting KEYWORD = Setting.of(SearchMode.KEYWORD, 0, 10);

    @Test
    void anAnswerInTheFirstFiveIsNoMiss() {
        assertEquals(NONE, MissReason.of(1, 1));
        assertEquals(NONE, MissReason.of(5, 1));
        assertEquals(NONE, MissReason.of(5, null));
    }

    @Test
    void anAnswerFurtherDownIsARankingMissWhateverTheDocumentsRank() {
        assertEquals(RANKING, MissReason.of(6, 6));
        assertEquals(RANKING, MissReason.of(150, 40));
        assertEquals(RANKING, MissReason.of(6, null));
    }

    @Test
    void withoutAnAnswerTheDocumentDecides() {
        assertEquals(PASSAGE, MissReason.of(0, 1));
        assertEquals(PASSAGE, MissReason.of(0, 10));
        assertEquals(DOCUMENT, MissReason.of(0, 11));
        assertEquals(DOCUMENT, MissReason.of(0, 0));
        assertEquals(PASSAGE, MissReason.of(0, null), "no document named, so none can be wrong");
    }

    @Test
    void onlyAnExpectationWithDocumentsHasADocumentRank() {
        assertNull(EvaluationService.documentOnly(new Expect(List.of("6-11"), null, null, null)));
        assertEquals(new Expect(null, null, null, List.of("a.pdf")),
                EvaluationService.documentOnly(new Expect(List.of("6-11"), List.of("6-4"), null, List.of("a.pdf"))));
    }

    @Test
    void reasonsAreCountedPerSettingWithZerosAndTheDocumentInTheFirstThree() {
        List<MissSummary> misses = EvaluationService.misses(List.of(VECTOR), List.of(report("a", null, NONE, 1),
                report("b", null, DOCUMENT, 0), report("c", null, RANKING, 4), report("d", null, PASSAGE, null)));

        assertEquals(1, misses.size(), "no groups in the set, none in the report");
        assertEquals(new MissSummary("VECTOR w0", null, 4,
                Map.of(NONE, 1, RANKING, 1, PASSAGE, 1, DOCUMENT, 1), 3, 1), misses.getFirst());
        assertEquals(Map.of(NONE, 1, RANKING, 0, PASSAGE, 0, DOCUMENT, 0),
                EvaluationService.misses(List.of(VECTOR), List.of(report("a", null, NONE, 3))).getFirst().reasons());
    }

    @Test
    void groupsFollowTheWholeSetWithTheUngroupedLast() {
        List<MissSummary> misses = EvaluationService.misses(List.of(VECTOR, KEYWORD),
                List.of(report("a", null, NONE, 1), report("b", "table", DOCUMENT, 0), report("c", "safety", NONE, 1)));

        assertEquals(List.of("null VECTOR w0", "null KEYWORD", "table VECTOR w0", "table KEYWORD", "safety VECTOR w0",
                        "safety KEYWORD", "(ungrouped) VECTOR w0", "(ungrouped) KEYWORD"),
                misses.stream().map(m -> m.group() + " " + m.setting()).toList());
        assertEquals(1, misses.get(2).reasons().get(DOCUMENT).intValue());
    }

    /** A question with the same outcome in both settings. */
    private static QuestionReport report(String id, @Nullable String group, MissReason reason,
                                         @Nullable Integer documentRank) {
        Map<String, Integer> documents = documentRank == null ? Map.of()
                : Map.of("VECTOR w0", documentRank, "KEYWORD", documentRank);
        return new QuestionReport(id, "?", group, Map.of(), Map.of(), Map.of(), Map.of(), documents,
                Map.of("VECTOR w0", reason, "KEYWORD", reason), null, null);
    }
}
