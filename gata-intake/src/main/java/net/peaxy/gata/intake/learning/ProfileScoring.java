package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.profile.ProfileEvaluation;
import net.peaxy.gata.intake.extraction.profile.ProfileParser;
import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Scores a generated profile the way existing profiles are scored: its YAML tree is read by
 * {@link ProfileParser}, as a saved profile's would be, and every document is built and measured by
 * {@link ProfileEvaluation}. A generator and the analysis both score through here, so the score a
 * generator optimizes is the score the report shows.
 */
@Component
public class ProfileScoring {

    /** The conventions of a profile tree; throws when ProfileParser rejects it. */
    public DocumentConventions conventions(Map<String, Object> tree) {
        return new PatternConventions(ProfileParser.parse(tree));
    }

    /** One document built and measured: its structure, score and outline agreement. */
    public ProfileEvaluation evaluate(ContentList list, DocumentConventions conventions) {
        return ProfileEvaluation.of(list, conventions);
    }

    /** One document's score and outline agreement. */
    public ExistingProposal.SampleScore score(ContentList list, DocumentConventions conventions) {
        ProfileEvaluation evaluation = evaluate(list, conventions);
        return new ExistingProposal.SampleScore(evaluation.score().score(), evaluation.agreement().overall());
    }

    /** Mean score of a profile tree over the documents, each counting equally. */
    public double mean(Map<String, Object> tree, List<ContentList> lists) {
        if (lists.isEmpty()) {
            throw new IllegalArgumentException("No document to score the profile on");
        }
        DocumentConventions conventions = conventions(tree);
        double sum = 0;
        for (ContentList list : lists) {
            sum += ProfileEvaluation.of(list, conventions).score().score();
        }
        return sum / lists.size();
    }
}
