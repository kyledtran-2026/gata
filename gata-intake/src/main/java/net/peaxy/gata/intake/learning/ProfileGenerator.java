package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.mineru.content.ContentList;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Writes a profile for one group of samples from its training documents. The analysis scores the
 * result on the whole group and compares it with the best existing profile, so a generator only
 * proposes; whether its profile is better is decided the same way for every generator.
 */
public interface ProfileGenerator {

    /** The proposals this generator makes. */
    ProposalGenerator kind();

    /** Recorded on every proposal; changed with any change of what the generator writes. */
    String version();

    /**
     * @param heartbeat called between expensive steps; throws to stop the generator
     * @return empty when the documents give the generator nothing to propose
     */
    Optional<GeneratedProfile> generate(GenerationRequest request, Runnable heartbeat);

    /**
     * A group's training documents.
     *
     * @param chunking       the chunking section of the group's best existing profile, kept as it is:
     *                       learning concerns headings, and chunk sizes are the deployment's choice
     * @param baselineName   the group's best existing profile, the one the proposal is compared with
     * @param baselineSource that profile's YAML, for a generator that starts from it
     */
    record GenerationRequest(UUID sessionId, int groupNo, List<TrainingDocument> documents,
                             Map<String, Object> chunking, String baselineName, String baselineSource) {

        public GenerationRequest {
            documents = List.copyOf(documents);
        }
    }

    /**
     * @param pageLabels the document has chapter-page labels some profile could measure
     */
    record TrainingDocument(UUID documentId, String filename, ContentList list, boolean pageLabels) {
    }

    /**
     * @param source      the profile YAML as a person reviews it and as it is saved when accepted
     * @param tree        the tree the source reads back to, which is what was scored
     * @param searchScore mean score on the documents the generator was given
     * @param details     how the generator arrived at it, for the proposal's evidence
     * @param model       the model it was written with and what that cost; null for induction
     */
    record GeneratedProfile(String name, String source, Map<String, Object> tree, double searchScore,
                            LearningReport.Generation details, @Nullable ModelUse model) {

        /** A profile written without a model. */
        public GeneratedProfile(String name, String source, Map<String, Object> tree, double searchScore,
                                LearningReport.Generation details) {
            this(name, source, tree, searchScore, details, null);
        }
    }
}
