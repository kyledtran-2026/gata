package net.peaxy.gata.intake.learning.extraction;

import net.peaxy.gata.intake.extraction.profile.OutlineAgreement;
import net.peaxy.gata.intake.extraction.profile.ProfileEvaluation;
import net.peaxy.gata.intake.extraction.profile.ProfileScore;
import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * Scores one profile on a set of documents: each document through {@link ProfileEvaluation}, the
 * same path recommendations and the resolver use, and the means over the set.
 *
 * <p>The documents' content lists are passed in already loaded, so a learning session that tries
 * hundreds of rule variants reads each list once and builds from memory. Documents count equally:
 * the question is which rules fit the family, not which document is longest.
 *
 * <p>Pure, with no Spring dependency, so generators and the benchmark call it directly.
 */
public final class ProfileEvaluator {

    private ProfileEvaluator() {
    }

    /** A document of the set: its id, a name for reports, and its parsed content. */
    public record Sample(UUID documentId, String name, ContentList list) {

        public Sample {
            Objects.requireNonNull(list, "list");
        }
    }

    /** @param buildMillis time to build and score the document, for sizing searches */
    public record DocumentResult(UUID documentId, String name, ProfileScore score, OutlineAgreement agreement,
                                 long buildMillis) {
    }

    /**
     * @param meanPageLabelAgreement mean over the documents that have enough chapter-page labels; null when none has
     * @param meanContentsAgreement  mean over the documents that have enough contents entries; null when none has
     */
    public record Result(List<DocumentResult> documents, double meanScore, @Nullable Double meanPageLabelAgreement,
                         @Nullable Double meanContentsAgreement) {

        public Result {
            documents = List.copyOf(documents);
        }

        /** Mean of the agreement measures present; null when the set has neither. */
        public @Nullable Double meanAgreement() {
            if (meanPageLabelAgreement == null) {
                return meanContentsAgreement;
            }
            return meanContentsAgreement == null ? meanPageLabelAgreement
                    : (meanPageLabelAgreement + meanContentsAgreement) / 2;
        }
    }

    public static Result evaluate(List<Sample> samples, DocumentConventions conventions) {
        List<DocumentResult> results = new ArrayList<>(samples.size());
        for (Sample sample : samples) {
            long start = System.nanoTime();
            ProfileEvaluation eval = ProfileEvaluation.of(sample.list(), conventions);
            results.add(new DocumentResult(sample.documentId(), sample.name(), eval.score(), eval.agreement(),
                    (System.nanoTime() - start) / 1_000_000));
        }
        return new Result(results,
                results.stream().mapToDouble(r -> r.score().score()).average().orElse(0),
                mean(results, a -> a.pageLabels()),
                mean(results, a -> a.contents()));
    }

    private static @Nullable Double mean(List<DocumentResult> results,
                                         Function<OutlineAgreement, OutlineAgreement.@Nullable Measure> measure) {
        var shares = results.stream()
                .map(r -> measure.apply(r.agreement()))
                .filter(Objects::nonNull)
                .mapToDouble(OutlineAgreement.Measure::share)
                .summaryStatistics();
        return shares.getCount() == 0 ? null : shares.getAverage();
    }
}
