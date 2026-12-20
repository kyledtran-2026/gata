package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.LearningSessionRepository.NewProposal;
import net.peaxy.gata.intake.learning.LearningSessionRepository.ProposedProfile;
import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * A generated profile's proposal for one group: its scores beside the baseline's (the group's
 * EXISTING proposal), and the flags a reviewer must see (claude/extraction-learning-plan.md,
 * section 4).
 *
 * <ul>
 * <li>{@link ProposalFlag#NOT_BETTER}: it does not beat the baseline by
 *     {@code gata.learning.proposal-margin}, compared on the holdout, or on the training samples
 *     when the group has no holdout.</li>
 * <li>{@link ProposalFlag#LOWER_AGREEMENT}: its outline agreement is below the baseline's by more
 *     than {@code gata.learning.agreement-tolerance}, or it has none where the baseline had one (its
 *     structure no longer finds the chapters the page labels or contents name).</li>
 * <li>{@link ProposalFlag#UNVALIDATED} and {@link ProposalFlag#SMALL_GROUP}: as on the baseline.</li>
 * </ul>
 *
 * <p>Means are taken as for the baseline: training and holdout scores over their roles, agreement
 * over every sample that has one. Pure.
 */
public final class GeneratedProposal {

    private GeneratedProposal() {
    }

    /**
     * @param roles    the group's samples with their roles
     * @param scores   the generated profile's score on every sample of the group
     * @param baseline the group's EXISTING proposal
     * @param model    the model the profile was written with; null for induction
     */
    public static NewProposal of(ProposalGenerator generator, Map<UUID, SampleRole> roles,
                                 Map<UUID, ExistingProposal.SampleScore> scores, NewProposal baseline, boolean small,
                                 double margin, double tolerance, ProposedProfile profile, String evidence,
                                 String generatorVersion, long durationMs, @Nullable ModelUse model) {
        if (generator == ProposalGenerator.EXISTING) {
            throw new IllegalArgumentException("An EXISTING proposal is not generated");
        }
        if (!scores.keySet().containsAll(roles.keySet())) {
            throw new IllegalArgumentException("The generated profile was not scored on every sample of group "
                    + baseline.groupNo());
        }
        double train = Objects.requireNonNull(mean(roles, scores, SampleRole.TRAIN::equals),
                () -> "Group " + baseline.groupNo() + " has no TRAIN sample");
        Double holdout = mean(roles, scores, SampleRole.HOLDOUT::equals);
        Double agreement = meanAgreement(roles, scores);

        Set<ProposalFlag> flags = EnumSet.noneOf(ProposalFlag.class);
        boolean compareHoldout = holdout != null && baseline.baselineHoldoutScore() != null;
        double mine = compareHoldout ? holdout : train;
        double theirs = compareHoldout ? baseline.baselineHoldoutScore() : baseline.baselineTrainScore();
        if (mine < theirs + margin) {
            flags.add(ProposalFlag.NOT_BETTER);
        }
        Double baselineAgreement = baseline.baselineAgreement();
        if (baselineAgreement != null && (agreement == null || agreement < baselineAgreement - tolerance)) {
            flags.add(ProposalFlag.LOWER_AGREEMENT);
        }
        if (holdout == null) {
            flags.add(ProposalFlag.UNVALIDATED);
        }
        if (small) {
            flags.add(ProposalFlag.SMALL_GROUP);
        }
        return new NewProposal(baseline.groupNo(), generator, baseline.baselineProfileId(), train, holdout,
                baseline.baselineTrainScore(), baseline.baselineHoldoutScore(), agreement, baselineAgreement, flags,
                evidence, generatorVersion, durationMs, profile, model);
    }

    private static @Nullable Double mean(Map<UUID, SampleRole> roles, Map<UUID, ExistingProposal.SampleScore> scores,
                                         Predicate<SampleRole> role) {
        var stats = roles.entrySet().stream()
                .filter(e -> role.test(e.getValue()))
                .mapToDouble(e -> scores.get(e.getKey()).score())
                .summaryStatistics();
        return stats.getCount() == 0 ? null : stats.getAverage();
    }

    private static @Nullable Double meanAgreement(Map<UUID, SampleRole> roles,
                                                  Map<UUID, ExistingProposal.SampleScore> scores) {
        var stats = roles.keySet().stream()
                .map(id -> scores.get(id).agreement())
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .summaryStatistics();
        return stats.getCount() == 0 ? null : stats.getAverage();
    }
}
