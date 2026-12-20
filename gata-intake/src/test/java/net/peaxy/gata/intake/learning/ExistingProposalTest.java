package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.ExistingProposal.Choice;
import net.peaxy.gata.intake.learning.ExistingProposal.SampleScore;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExistingProposalTest {

    private static final UUID GENERIC = UUID.nameUUIDFromBytes("generic".getBytes());
    private static final UUID MIL_STD = UUID.nameUUIDFromBytes("mil-std".getBytes());
    private static final UUID A = UUID.nameUUIDFromBytes("a".getBytes());
    private static final UUID B = UUID.nameUUIDFromBytes("b".getBytes());
    private static final UUID C = UUID.nameUUIDFromBytes("c".getBytes());
    private static final UUID D = UUID.nameUUIDFromBytes("d".getBytes());

    private static Map<UUID, SampleRole> roles(Object... pairs) {
        Map<UUID, SampleRole> roles = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            roles.put((UUID) pairs[i], (SampleRole) pairs[i + 1]);
        }
        return roles;
    }

    @Test
    void theBestTrainingScoreWinsAndTheHoldoutIsOnlyReported() {
        Map<UUID, SampleRole> roles = roles(A, SampleRole.TRAIN, B, SampleRole.TRAIN, C, SampleRole.TRAIN,
                D, SampleRole.HOLDOUT);
        Map<UUID, Map<UUID, SampleScore>> scores = Map.of(
                GENERIC, Map.of(A, new SampleScore(0.5, 0.6), B, new SampleScore(0.5, null),
                        C, new SampleScore(0.5, 0.8), D, new SampleScore(0.9, 0.9)),
                MIL_STD, Map.of(A, new SampleScore(0.8, 0.9), B, new SampleScore(0.7, null),
                        C, new SampleScore(0.6, 1.0), D, new SampleScore(0.4, 0.5)));

        Choice choice = ExistingProposal.choose(1, roles, List.of(GENERIC, MIL_STD), scores, false);

        assertEquals(MIL_STD, choice.best().profileId(), "holdout 0.9 for generic does not decide");
        assertEquals(0.7, choice.best().trainScore(), 1e-9);
        assertEquals(0.4, (double) choice.best().holdoutScore(), 1e-9);
        assertEquals((0.9 + 1.0 + 0.5) / 3, (double) choice.best().agreement(), 1e-9, "samples without agreement are skipped");
        assertEquals(List.of(MIL_STD, GENERIC), choice.ranking().stream().map(ExistingProposal.Ranked::profileId).toList());
        assertEquals(Set.of(), choice.flags());
    }

    @Test
    void aTieKeepsTheResolversOrder() {
        Map<UUID, SampleRole> roles = roles(A, SampleRole.TRAIN);
        Map<UUID, Map<UUID, SampleScore>> scores = Map.of(
                GENERIC, Map.of(A, new SampleScore(0.6, null)), MIL_STD, Map.of(A, new SampleScore(0.6, null)));

        assertEquals(GENERIC, ExistingProposal.choose(1, roles, List.of(GENERIC, MIL_STD), scores, false)
                .best().profileId());
        assertEquals(MIL_STD, ExistingProposal.choose(1, roles, List.of(MIL_STD, GENERIC), scores, false)
                .best().profileId());
    }

    @Test
    void aGroupWithoutHoldoutIsUnvalidatedAndASmallOneSaysSo() {
        Map<UUID, SampleRole> roles = roles(A, SampleRole.TRAIN, B, SampleRole.TRAIN);
        Map<UUID, Map<UUID, SampleScore>> scores = Map.of(
                GENERIC, Map.of(A, new SampleScore(0.6, null), B, new SampleScore(0.4, null)));

        Choice choice = ExistingProposal.choose(2, roles, List.of(GENERIC), scores, true);

        assertNull(choice.best().holdoutScore());
        assertNull(choice.best().agreement());
        assertEquals(List.of(ProposalFlag.UNVALIDATED, ProposalFlag.SMALL_GROUP), List.copyOf(choice.flags()),
                "declaration order");
    }

    @Test
    void missingScoresAreRefused() {
        Map<UUID, SampleRole> roles = roles(A, SampleRole.TRAIN, B, SampleRole.TRAIN);
        Map<UUID, Map<UUID, SampleScore>> scores = Map.of(GENERIC, Map.of(A, new SampleScore(0.6, null)));

        assertThrows(IllegalArgumentException.class,
                () -> ExistingProposal.choose(1, roles, List.of(GENERIC), scores, false));
        assertThrows(IllegalArgumentException.class,
                () -> ExistingProposal.choose(1, roles, List.of(), scores, false));
        assertThrows(IllegalArgumentException.class,
                () -> ExistingProposal.choose(1, roles(A, SampleRole.HOLDOUT), List.of(GENERIC), scores, false));
    }
}
