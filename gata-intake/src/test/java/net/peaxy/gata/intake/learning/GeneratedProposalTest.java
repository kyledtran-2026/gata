package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.ExistingProposal.SampleScore;
import net.peaxy.gata.intake.learning.LearningSessionRepository.NewProposal;
import net.peaxy.gata.intake.learning.LearningSessionRepository.ProposedProfile;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GeneratedProposalTest {

    private static final UUID A = UUID.nameUUIDFromBytes("a".getBytes());
    private static final UUID B = UUID.nameUUIDFromBytes("b".getBytes());
    private static final UUID C = UUID.nameUUIDFromBytes("c".getBytes());
    private static final UUID D = UUID.nameUUIDFromBytes("d".getBytes());
    private static final UUID MIL_STD = UUID.nameUUIDFromBytes("mil-std".getBytes());
    private static final ProposedProfile PROFILE = new ProposedProfile("induced-0193c0de-g1", "name: x\n", "{}",
            "0".repeat(64));
    private static final double MARGIN = 0.05;
    private static final double TOLERANCE = 0.1;

    private static Map<UUID, SampleRole> withHoldout() {
        Map<UUID, SampleRole> roles = new LinkedHashMap<>();
        roles.put(A, SampleRole.TRAIN);
        roles.put(B, SampleRole.TRAIN);
        roles.put(C, SampleRole.TRAIN);
        roles.put(D, SampleRole.HOLDOUT);
        return roles;
    }

    private static Map<UUID, SampleRole> withoutHoldout() {
        Map<UUID, SampleRole> roles = new LinkedHashMap<>();
        roles.put(A, SampleRole.TRAIN);
        roles.put(B, SampleRole.TRAIN);
        roles.put(C, SampleRole.TRAIN);
        return roles;
    }

    private static NewProposal baseline(double train, Double holdout, Double agreement) {
        Set<ProposalFlag> flags = EnumSet.noneOf(ProposalFlag.class);
        return new NewProposal(1, ProposalGenerator.EXISTING, MIL_STD, train, holdout, train, holdout, agreement,
                agreement, flags, "{}", "existing-1", 400, null);
    }

    private static Map<UUID, SampleScore> scores(double a, double b, double c, double d, Double agreement) {
        Map<UUID, SampleScore> s = new LinkedHashMap<>();
        s.put(A, new SampleScore(a, agreement));
        s.put(B, new SampleScore(b, agreement));
        s.put(C, new SampleScore(c, agreement));
        s.put(D, new SampleScore(d, agreement));
        return s;
    }

    private static NewProposal of(Map<UUID, SampleRole> roles, Map<UUID, SampleScore> scores, NewProposal baseline,
                                  boolean small) {
        return GeneratedProposal.of(ProposalGenerator.DETERMINISTIC, roles, scores, baseline, small, MARGIN, TOLERANCE,
                PROFILE, "{\"documents\":[]}", "induction-1", 7000, null);
    }

    @Test
    void aProfileBetterOnTheHoldoutCarriesNoFlag() {
        NewProposal p = of(withHoldout(), scores(0.8, 0.9, 1.0, 0.85, 0.9), baseline(0.7, 0.75, 0.9), false);

        assertEquals(0.9, p.trainScore(), 1e-9);
        assertEquals(0.85, p.holdoutScore(), 1e-9);
        assertEquals(0.7, p.baselineTrainScore(), 1e-9);
        assertEquals(0.75, p.baselineHoldoutScore(), 1e-9);
        assertEquals(0.9, p.agreement(), 1e-9);
        assertEquals(Set.of(), Set.copyOf(p.flags()));
        assertEquals(ProposalGenerator.DETERMINISTIC, p.generator());
        assertEquals(MIL_STD, p.baselineProfileId());
        assertSame(PROFILE, p.profile());
        assertEquals("induction-1", p.generatorVersion());
        assertEquals(7000, p.durationMs());
        assertNull(p.model());
    }

    @Test
    void theModelIsKeptOnTheProposal() {
        ModelUse model = new ModelUse("qwen3-32b", "0a1b2c3d4e5f", 52_000, 9_000);

        NewProposal p = GeneratedProposal.of(ProposalGenerator.LLM, withHoldout(), scores(0.9, 0.9, 0.9, 0.9, null),
                baseline(0.7, 0.7, null), false, MARGIN, TOLERANCE, PROFILE, "{}", "llm-1", 90_000, model);

        assertSame(model, p.model());
        assertEquals(ProposalGenerator.LLM, p.generator());
    }

    @Test
    void notBeatingTheBaselineByTheMarginOnTheHoldoutIsNotBetter() {
        // better on training (0.9 against 0.7), but the holdout decides: 0.79 < 0.75 + 0.05
        NewProposal p = of(withHoldout(), scores(0.8, 0.9, 1.0, 0.79, 0.9), baseline(0.7, 0.75, 0.9), false);

        assertEquals(Set.of(ProposalFlag.NOT_BETTER), Set.copyOf(p.flags()));
    }

    @Test
    void withoutAHoldoutTheTrainingScoresAreComparedAndTheProposalIsUnvalidated() {
        NewProposal better = of(withoutHoldout(), scores(0.8, 0.8, 0.8, 0, null), baseline(0.7, null, null), false);
        NewProposal worse = of(withoutHoldout(), scores(0.74, 0.74, 0.74, 0, null), baseline(0.7, null, null), true);

        assertNull(better.holdoutScore());
        assertEquals(Set.of(ProposalFlag.UNVALIDATED), Set.copyOf(better.flags()));
        assertEquals(Set.of(ProposalFlag.NOT_BETTER, ProposalFlag.UNVALIDATED, ProposalFlag.SMALL_GROUP),
                Set.copyOf(worse.flags()));
    }

    @Test
    void agreementBelowTheBaselinesByMoreThanTheToleranceIsFlagged() {
        NewProposal within = of(withHoldout(), scores(0.9, 0.9, 0.9, 0.9, 0.81), baseline(0.7, 0.7, 0.9), false);
        NewProposal below = of(withHoldout(), scores(0.9, 0.9, 0.9, 0.9, 0.79), baseline(0.7, 0.7, 0.9), false);
        NewProposal lost = of(withHoldout(), scores(0.9, 0.9, 0.9, 0.9, null), baseline(0.7, 0.7, 0.9), false);
        NewProposal none = of(withHoldout(), scores(0.9, 0.9, 0.9, 0.9, null), baseline(0.7, 0.7, null), false);

        assertEquals(Set.of(), Set.copyOf(within.flags()));
        assertEquals(Set.of(ProposalFlag.LOWER_AGREEMENT), Set.copyOf(below.flags()));
        assertEquals(Set.of(ProposalFlag.LOWER_AGREEMENT), Set.copyOf(lost.flags()),
                "no agreement where the baseline had one: the chapters the labels name are no longer found");
        assertEquals(Set.of(), Set.copyOf(none.flags()));
    }

    @Test
    void agreementIsTheMeanOverEverySampleThatHasOne() {
        Map<UUID, SampleScore> s = scores(0.9, 0.9, 0.9, 0.9, null);
        s.put(A, new SampleScore(0.9, 0.6));
        s.put(D, new SampleScore(0.9, 1.0));

        assertEquals(0.8, of(withHoldout(), s, baseline(0.7, 0.7, null), false).agreement(), 1e-9);
    }

    @Test
    void everySampleMustBeScoredAndAnExistingProfileIsNotGenerated() {
        Map<UUID, SampleScore> missing = scores(0.9, 0.9, 0.9, 0.9, null);
        missing.remove(D);

        assertThrows(IllegalArgumentException.class,
                () -> of(withHoldout(), missing, baseline(0.7, 0.7, null), false));
        assertThrows(IllegalArgumentException.class, () -> GeneratedProposal.of(ProposalGenerator.EXISTING,
                withHoldout(), scores(0.9, 0.9, 0.9, 0.9, null), baseline(0.7, 0.7, null), false, MARGIN, TOLERANCE,
                PROFILE, "{}", "existing-1", 1, null));
    }
}
