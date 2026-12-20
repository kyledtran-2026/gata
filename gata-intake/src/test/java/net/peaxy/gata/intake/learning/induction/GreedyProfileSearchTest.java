package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile.UnnumberedTitles;
import net.peaxy.gata.intake.learning.induction.ProfileDraft.DraftRule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The search on the chapter-dash manual's options (chapter, appendix, section, paragraph,
 * lettered-paragraph, pageLabels, prefixSequence), scored by a stand-in whose value each move
 * changes by a known amount, so the moves kept and their order follow from the gains alone.
 */
class GreedyProfileSearchTest {

    private static final RuleInducer.Induction INDUCTION =
            RuleInducer.induce(InductionFixtures.chapterDashManual(), 0.02, 0.8);

    private static ProfileDraft start() {
        return ProfileDraft.start("induced-test-g1", "test", InductionFixtures.chunking());
    }

    private static DraftRule rule(ProfileDraft draft, String template) {
        return draft.rules().stream().filter(r -> r.option().template().name().equals(template)).findFirst()
                .orElse(null);
    }

    /**
     * From 0.2: the paragraph rule +0.3 (but -0.1 while run-in, +0.03 at depth offset 1), chapter
     * +0.15, pageLabels +0.02, unnumbered titles as body +0.01, appendix +0.004 (below the minimum
     * gain), section -0.03, lettered paragraphs and prefixSequence nothing.
     */
    private static double score(ProfileDraft d) {
        double s = 0.2;
        DraftRule paragraph = rule(d, "paragraph");
        if (paragraph != null) {
            s += 0.3;
            s -= paragraph.paragraphs() ? 0.1 : 0;
            s += paragraph.depth() == 1 ? 0.03 : 0;
        }
        s += rule(d, "chapter") != null ? 0.15 : 0;
        s += rule(d, "appendix") != null ? 0.004 : 0;
        s -= rule(d, "section") != null ? 0.03 : 0;
        s += d.pageLabels() != null ? 0.02 : 0;
        s += d.unnumberedTitles() == UnnumberedTitles.BODY ? 0.01 : 0;
        return s;
    }

    private static final Runnable NO_HEARTBEAT = () -> {
    };

    @Test
    void eachRoundKeepsTheMoveThatGainsMostUntilNoneGainsEnough() {
        GreedyProfileSearch.Result r = GreedyProfileSearch.search(start(), INDUCTION, GreedyProfileSearchTest::score,
                300, NO_HEARTBEAT);

        String depthMove = (INDUCTION.rules().stream().filter(o -> o.template().name().equals("paragraph")).findFirst()
                .orElseThrow().template().usesDepthOffset() ? "depthOffset" : "depth") + " 1 for paragraph";
        assertEquals(List.of("add paragraph", "add chapter", "titles only for paragraph", depthMove, "add pageLabels",
                "unnumberedTitles BODY"), r.steps().stream().map(GreedyProfileSearch.Step::move).toList());
        assertEquals(0.71, r.score(), 1e-9);
        assertEquals(List.of("chapter", "paragraph"),
                r.best().rules().stream().map(x -> x.option().template().name()).toList(), "in profile order");
        assertFalse(rule(r.best(), "paragraph").paragraphs());
        assertEquals(1, rule(r.best(), "paragraph").depth());
        assertTrue(r.best().pageLabels() != null);
        assertFalse(r.best().prefixSequence(), "a move that gains nothing is not kept");
        assertTrue(rule(r.best(), "appendix") == null, "a gain below the minimum is not kept");
        assertFalse(r.exhausted());
        assertEquals(0.15, r.steps().get(1).gain(), 1e-9);
    }

    @Test
    void aDraftIsScoredOnceHoweverOftenAMoveLeadsBackToIt() {
        List<Map<String, Object>> scored = new ArrayList<>();
        GreedyProfileSearch.Result r = GreedyProfileSearch.search(start(), INDUCTION, d -> {
            scored.add(d.tree());
            return score(d);
        }, 300, NO_HEARTBEAT);

        Set<Map<String, Object>> distinct = new HashSet<>(scored);
        assertEquals(scored.size(), distinct.size(), "no tree scored twice");
        assertEquals(scored.size(), r.evaluations());
    }

    @Test
    void theEvaluationLimitStopsTheSearchWithTheBestFoundSoFar() {
        GreedyProfileSearch.Result r = GreedyProfileSearch.search(start(), INDUCTION, GreedyProfileSearchTest::score,
                4, NO_HEARTBEAT);

        assertTrue(r.exhausted());
        assertEquals(4, r.evaluations());
        // start, then add chapter, appendix and section: chapter is the best of those
        assertEquals(List.of("add chapter"), r.steps().stream().map(GreedyProfileSearch.Step::move).toList());
        assertEquals(0.35, r.score(), 1e-9);
    }

    @Test
    void theHeartbeatRunsBeforeEveryEvaluationAndCanStopTheSearch() {
        int[] beats = {0};
        GreedyProfileSearch.Result r = GreedyProfileSearch.search(start(), INDUCTION, GreedyProfileSearchTest::score,
                300, () -> beats[0]++);
        assertEquals(r.evaluations(), beats[0]);

        int[] left = {3};
        IllegalStateException stopped = assertThrows(IllegalStateException.class, () ->
                GreedyProfileSearch.search(start(), INDUCTION, GreedyProfileSearchTest::score, 300, () -> {
                    if (left[0]-- == 0) {
                        throw new IllegalStateException("lease lost");
                    }
                }));
        assertEquals("lease lost", stopped.getMessage());
    }

    @Test
    void whenNothingGainsTheStartIsKept() {
        ProfileDraft start = start();
        GreedyProfileSearch.Result r = GreedyProfileSearch.search(start, INDUCTION, d -> 0.4, 300, NO_HEARTBEAT);

        assertSame(start, r.best());
        assertTrue(r.steps().isEmpty());
        // the start and every move open from it: five rules, pageLabels, prefixSequence, unnumberedTitles
        assertEquals(1 + 5 + 1 + 1 + 1, r.evaluations());
    }

    @Test
    void theSameOptionsGiveTheSameProfile() {
        GreedyProfileSearch.Result a = GreedyProfileSearch.search(start(), INDUCTION, GreedyProfileSearchTest::score,
                300, NO_HEARTBEAT);
        GreedyProfileSearch.Result b = GreedyProfileSearch.search(start(), INDUCTION, GreedyProfileSearchTest::score,
                300, NO_HEARTBEAT);

        assertEquals(a.best().tree(), b.best().tree());
        assertEquals(a.steps(), b.steps());
    }
}
