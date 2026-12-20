package net.peaxy.gata.intake.learning;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * What one analysis found, stored as gata_learning_sessions.report and served with the session's
 * proposals. Written when the analysis finishes and frozen when the session is applied, so the record
 * shows what was decided and from what.
 *
 * @param samplesUsed parsed samples the analysis scored
 * @param warnings    what a person should know before trusting the groups (too few samples, samples still parsing)
 * @param waiting     samples still parsing, left out of this analysis; analyze again once they are parsed
 * @param excluded    samples left out, with the reason, a person's exclusions included
 * @param profiles    the profiles scored, in the resolver's order
 * @param durationMs  time the analysis took
 */
public record LearningReport(int analysisNo, ProposalMethod method, int samplesUsed, List<String> warnings,
                             List<SampleRef> waiting, List<Excluded> excluded, List<Group> groups,
                             List<ProfileRef> profiles, long durationMs) {

    public LearningReport {
        warnings = List.copyOf(warnings);
        waiting = List.copyOf(waiting);
        excluded = List.copyOf(excluded);
        groups = List.copyOf(groups);
        profiles = List.copyOf(profiles);
    }

    public record SampleRef(UUID documentId, String filename) {
    }

    public record Excluded(UUID documentId, String filename, SampleExclusion reason) {
    }

    /**
     * @param small         fewer samples than gata.learning.min-group-size, and no group near enough to join
     * @param bestProfileId the existing profile with the best training score on the group
     */
    public record Group(int groupNo, boolean small, List<Member> documents, @Nullable UUID bestProfileId) {

        public Group {
            documents = List.copyOf(documents);
        }
    }

    public record Member(UUID documentId, String filename, SampleRole role, @Nullable Integer pinNo) {
    }

    public record ProfileRef(UUID profileId, String name, int version, boolean builtin) {
    }

    /**
     * What a proposal rests on, stored as gata_learning_proposals.evidence.
     *
     * @param documents  every sample of the group with its role, under the proposed profile
     * @param ranking    every existing profile on the group, best training score first; empty on a
     *                   generated proposal, whose baseline is the EXISTING proposal's first profile
     * @param generation how a generated profile was arrived at; null on an EXISTING proposal
     */
    public record Evidence(List<DocumentScore> documents, List<RankedProfile> ranking,
                           @Nullable Generation generation) {

        public Evidence {
            documents = List.copyOf(documents);
            ranking = List.copyOf(ranking);
        }

        /** The evidence of an EXISTING proposal. */
        public Evidence(List<DocumentScore> documents, List<RankedProfile> ranking) {
            this(documents, ranking, null);
        }
    }

    /**
     * How a generator arrived at its profile.
     *
     * @param searchDocuments training samples the profile was tuned on (at most
     *                        gata.learning.induction.max-documents), by file name
     * @param candidates      heading candidates found in them
     * @param shaped          candidates with a number or keyword
     * @param evaluations     candidate profiles scored
     * @param exhausted       the search stopped at gata.learning.induction.max-evaluations rather than
     *                        for lack of gain; raising the limit may give a better profile
     * @param steps           the moves kept, in order, each with the training score it reached
     * @param dropped         numbering schemes seen but not offered, with the reason
     * @param durationMs      time the generator took, scoring on the whole group not included
     * @param rounds          the chat model's rounds, each with its score or its problems; empty for
     *                        induction
     */
    public record Generation(List<String> searchDocuments, int candidates, int shaped, int evaluations,
                             boolean exhausted, List<Step> steps, List<Dropped> dropped, long durationMs,
                             List<Round> rounds) {

        public Generation {
            searchDocuments = List.copyOf(searchDocuments);
            steps = List.copyOf(steps);
            dropped = List.copyOf(dropped);
            rounds = rounds == null ? List.of() : List.copyOf(rounds);
        }

        /** How induction arrived at its profile: no model rounds. */
        public Generation(List<String> searchDocuments, int candidates, int shaped, int evaluations,
                          boolean exhausted, List<Step> steps, List<Dropped> dropped, long durationMs) {
            this(searchDocuments, candidates, shaped, evaluations, exhausted, steps, dropped, durationMs, List.of());
        }
    }

    /**
     * One round of the chat model.
     *
     * @param score    mean training score of the round's profile on the search samples; null when no
     *                 answer of the round was a valid profile
     * @param repairs  answers sent back with parser problems in this round
     * @param problems the parser problems of the round's last invalid answer; empty when it ended valid
     */
    public record Round(int round, @Nullable Double score, int repairs, List<String> problems) {

        public Round {
            problems = List.copyOf(problems);
        }
    }

    /** @param gain the rise in mean training score the move gave */
    public record Step(String move, double score, double gain) {
    }

    public record Dropped(String template, int matches, double support, double sequenceShare, String reason) {
    }

    /** @param agreement OutlineAgreement.overall(); null when the document has neither measure */
    public record DocumentScore(UUID documentId, String filename, SampleRole role, double score,
                                @Nullable Double agreement) {
    }

    public record RankedProfile(UUID profileId, String name, int version, double trainScore,
                                @Nullable Double holdoutScore, @Nullable Double agreement) {
    }
}
