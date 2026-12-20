package net.peaxy.gata.intake.learning;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The best existing profile for one group of samples: the {@link ProposalGenerator#EXISTING}
 * proposal, and the baseline a generated proposal must beat.
 *
 * <p>Profiles are ranked by their mean score on the group's TRAIN samples, each sample counting
 * equally; the HOLDOUT samples are scored too, but only reported, so the choice is made the way a
 * generator's would be and the two are compared fairly. A tie keeps the profile listed first, which
 * is how the resolver orders profiles (built-in before the customer's own, then by name).
 *
 * <p>Pure: the scores come in already computed, one per profile and sample.
 */
public final class ExistingProposal {

    /** @param agreement the sample's OutlineAgreement.overall(); null when it has neither measure */
    public record SampleScore(double score, @Nullable Double agreement) {
    }

    /**
     * One profile's means over the group.
     *
     * @param holdoutScore null when the group has no holdout
     * @param agreement    over the group's samples that have an agreement; null when none has
     */
    public record Ranked(UUID profileId, double trainScore, @Nullable Double holdoutScore, @Nullable Double agreement) {
    }

    /**
     * The chosen profile and how every profile did.
     *
     * @param ranking every profile scored, best training score first
     */
    public record Choice(int groupNo, Ranked best, Set<ProposalFlag> flags, List<Ranked> ranking) {

        public Choice {
            // Declaration order, so the flags read the same in every report.
            flags = Collections.unmodifiableSet(flags.isEmpty() ? EnumSet.noneOf(ProposalFlag.class) : EnumSet.copyOf(flags));
            ranking = List.copyOf(ranking);
        }
    }

    private ExistingProposal() {
    }

    /**
     * @param roles    the group's samples with their roles, in group order
     * @param profiles the profiles scored, in the resolver's order
     * @param scores   per profile, per sample; every profile must have a score for every sample
     * @param small    the group is flagged {@link ProposalFlag#SMALL_GROUP}
     */
    public static Choice choose(int groupNo, Map<UUID, SampleRole> roles, List<UUID> profiles,
                                Map<UUID, Map<UUID, SampleScore>> scores, boolean small) {
        if (profiles.isEmpty()) {
            throw new IllegalArgumentException("No profile to choose from for group " + groupNo);
        }
        if (!roles.containsValue(SampleRole.TRAIN)) {
            throw new IllegalArgumentException("Group " + groupNo + " has no TRAIN sample");
        }
        List<Ranked> ranking = new ArrayList<>();
        for (UUID profileId : profiles) {
            Map<UUID, SampleScore> byDocument = scores.get(profileId);
            if (byDocument == null || !byDocument.keySet().containsAll(roles.keySet())) {
                throw new IllegalArgumentException("Profile " + profileId + " was not scored on every sample of group "
                        + groupNo);
            }
            ranking.add(new Ranked(profileId,
                    Objects.requireNonNull(mean(roles, byDocument, SampleRole.TRAIN::equals)),
                    mean(roles, byDocument, SampleRole.HOLDOUT::equals),
                    meanAgreement(roles, byDocument)));
        }
        // Stable sort: equal training scores keep the resolver's order.
        ranking.sort(Comparator.comparingDouble(Ranked::trainScore).reversed());
        Set<ProposalFlag> flags = EnumSet.noneOf(ProposalFlag.class);
        if (!roles.containsValue(SampleRole.HOLDOUT)) {
            flags.add(ProposalFlag.UNVALIDATED);
        }
        if (small) {
            flags.add(ProposalFlag.SMALL_GROUP);
        }
        return new Choice(groupNo, ranking.getFirst(), flags, ranking);
    }

    /** Mean score of the samples whose role passes; null when none does. */
    private static @Nullable Double mean(Map<UUID, SampleRole> roles, Map<UUID, SampleScore> scores,
                                         Predicate<SampleRole> role) {
        var stats = roles.entrySet().stream()
                .filter(e -> role.test(e.getValue()))
                .mapToDouble(e -> scores.get(e.getKey()).score())
                .summaryStatistics();
        return stats.getCount() == 0 ? null : stats.getAverage();
    }

    private static @Nullable Double meanAgreement(Map<UUID, SampleRole> roles, Map<UUID, SampleScore> scores) {
        var stats = roles.keySet().stream()
                .map(id -> scores.get(id).agreement())
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .summaryStatistics();
        return stats.getCount() == 0 ? null : stats.getAverage();
    }
}
