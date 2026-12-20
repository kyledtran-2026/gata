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
     * @param documents every sample of the group with its role, under the proposed profile
     * @param ranking   every existing profile on the group, best training score first
     */
    public record Evidence(List<DocumentScore> documents, List<RankedProfile> ranking) {

        public Evidence {
            documents = List.copyOf(documents);
            ranking = List.copyOf(ranking);
        }
    }

    /** @param agreement OutlineAgreement.overall(); null when the document has neither measure */
    public record DocumentScore(UUID documentId, String filename, SampleRole role, double score,
                                @Nullable Double agreement) {
    }

    public record RankedProfile(UUID profileId, String name, int version, double trainScore,
                                @Nullable Double holdoutScore, @Nullable Double agreement) {
    }
}
