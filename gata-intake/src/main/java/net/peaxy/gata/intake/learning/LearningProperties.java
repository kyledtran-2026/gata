package net.peaxy.gata.intake.learning;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Learning session settings ({@code gata.learning.*}; claude/extraction-learning-plan.md, section 7).
 *
 * @param jobEnabled         run analyses on this instance; with false, sessions wait in ANALYZING
 *                           until an instance that runs them claims them
 * @param pollInterval       how often the job looks for sessions to analyze
 * @param leaseDuration      how long a claim on a session lasts without a heartbeat
 * @param heartbeatInterval  how often a running analysis renews its lease; at most half of leaseDuration
 * @param minSamples         below this many parsed samples the report warns that the groups may not hold
 * @param maxSamples         most samples one analysis uses, in the order they were added
 * @param holdoutShare       share of each group kept as HOLDOUT, at least one sample
 * @param minGroupSize       smaller groups are joined to the nearest group, or flagged SMALL_GROUP
 * @param groupDistance      samples closer than this (weighted Jaccard distance of their features)
 *                           are grouped together
 * @param smallGroupDistance a small group joins its nearest group only when closer than this; two
 *                           samples with different best profiles are some 0.6 to 0.75 apart, so this
 *                           lets a small group join its own family but not another
 * @param noStructureScore   a sample whose best score is below this, and that has fewer than
 *                           minHeadingsPerPage sections per page, has no structure to learn from
 * @param minHeadingsPerPage see noStructureScore
 * @param sameProfileMargin  samples whose best profile is the same and leads the next by this much
 *                           are grouped together before any distance is measured
 * @param proposalMargin     a generated proposal must beat the best existing profile's holdout score by this
 * @param agreementTolerance a proposal whose agreement is below the baseline's by more than this is
 *                           flagged LOWER_AGREEMENT
 * @param defaultMethod      used when a session is started or analyzed without a method
 */
@Validated
@ConfigurationProperties("gata.learning")
public record LearningProperties(
        @DefaultValue("true") boolean jobEnabled,
        @DefaultValue("10s") Duration pollInterval,
        @DefaultValue("5m") Duration leaseDuration,
        @DefaultValue("1m") Duration heartbeatInterval,
        @Positive @DefaultValue("10") int minSamples,
        @Positive @DefaultValue("50") int maxSamples,
        @DecimalMin("0.0") @DecimalMax("0.5") @DefaultValue("0.33") double holdoutShare,
        @Positive @DefaultValue("3") int minGroupSize,
        @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.5") double groupDistance,
        @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.6") double smallGroupDistance,
        @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.3") double noStructureScore,
        @DecimalMin("0.0") @DefaultValue("0.2") double minHeadingsPerPage,
        @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.1") double sameProfileMargin,
        @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.05") double proposalMargin,
        @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.1") double agreementTolerance,
        @NotNull @DefaultValue("DETERMINISTIC") ProposalMethod defaultMethod,
        @Valid @DefaultValue Induction induction,
        @Valid @DefaultValue Llm llm,
        @Valid @DefaultValue Fit fit) {

    /**
     * Deterministic induction (stage 6).
     *
     * @param minSupport     share of the heading candidates a numbering template must cover to be kept
     * @param maxEvaluations candidate profiles the greedy search may score per group
     * @param maxDocuments   training samples the search scores each candidate on; each costs about half a
     *                       second per evaluation and its content list is held in memory during the search
     */
    public record Induction(@DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.02") double minSupport,
                            @Positive @DefaultValue("300") int maxEvaluations,
                            @Positive @DefaultValue("8") int maxDocuments) {
    }

    /**
     * The chat-model generator (stage 7).
     *
     * @param maxRounds      rounds of scores and missed headings sent back to the model
     * @param maxRepairs     times parser problems are sent back within one round
     * @param headingSamples candidate headings shown to the model
     * @param maxTokens      output limit of one call: a profile's structure is a few thousand tokens,
     *                       and a reasoning model's thinking counts too
     */
    public record Llm(@Positive @DefaultValue("3") int maxRounds,
                      @DefaultValue("2") int maxRepairs,
                      @Positive @DefaultValue("150") int headingSamples,
                      @Positive @DefaultValue("8192") int maxTokens) {
    }

    /**
     * The fit report of a project in ACTIVE mode (stage 9).
     *
     * @param weakScore    a document whose run scored below this fits its profile weakly; the score
     *                     below which recommendations say no profile fits well
     * @param window       the most recent scored documents the suggestion looks at
     * @param suggestShare a learning session is suggested when more than this share of the window fits weakly
     * @param minDocuments a window with fewer scored documents suggests nothing: a few weak ones are not a trend
     */
    public record Fit(@DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.5") double weakScore,
                      @Positive @DefaultValue("50") int window,
                      @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.2") double suggestShare,
                      @Positive @DefaultValue("10") int minDocuments) {
    }

    public LearningProperties {
        induction = induction == null ? new Induction(0.02, 300, 8) : induction;
        llm = llm == null ? new Llm(3, 2, 150, 8192) : llm;
        fit = fit == null ? new Fit(0.5, 50, 0.2, 10) : fit;
        if (heartbeatInterval.multipliedBy(2).compareTo(leaseDuration) > 0) {
            throw new IllegalArgumentException("gata.learning.heartbeat-interval must be at most half of lease-duration, "
                    + "or leases expire between heartbeats");
        }
        if (smallGroupDistance < groupDistance) {
            throw new IllegalArgumentException("gata.learning.small-group-distance must be at least group-distance: "
                    + "a small group may join a group further away than two samples may, never only a nearer one");
        }
    }

    /** The grouping settings, for {@link SampleGrouper}. */
    public SampleGrouper.Settings grouping() {
        return new SampleGrouper.Settings(groupDistance, smallGroupDistance, minGroupSize, noStructureScore,
                minHeadingsPerPage, sameProfileMargin);
    }
}
