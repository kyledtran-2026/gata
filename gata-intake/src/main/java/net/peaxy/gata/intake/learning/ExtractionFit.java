package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.ExtractionFitRepository.FitRow;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * How well a project's documents fit the extraction profiles their runs used, and whether a
 * learning session is worth starting (claude/extraction-learning-plan.md, stage 9).
 *
 * <p>The measure is the score step 400 recorded on each document's active run: the same
 * {@code ProfileScore} recommendations and learning sessions rank profiles by, so "weak" means what
 * it means there (below {@code gata.learning.fit.weak-score}, 0.5). A suggestion looks at the most
 * recent documents only, because drift is new documents of a family the profiles were not written
 * for: an old weak document has been weak all along and was presumably accepted.
 *
 * <p>The report only suggests. A project with an open session is not suggested another; the report
 * names the session instead. Pure: it is built from the rows, so it is tested without a database.
 *
 * @param since      runs completed before this are left out; null for all
 * @param documents  active documents with a completed run in the report
 * @param unscored   of those, documents without a recorded score (images, runs older than the score)
 * @param profiles   per profile the documents used, the most used first
 * @param recent     the window the suggestion is decided on
 * @param reason     why a session is or is not suggested, in words
 * @param openSessionId the project's open learning session; null when it has none
 */
public record ExtractionFit(UUID projectId, @Nullable Instant since, Settings settings, int documents, int unscored,
                            List<ProfileFit> profiles, Recent recent, boolean learningSuggested, String reason,
                            @Nullable UUID openSessionId) {

    public ExtractionFit {
        profiles = List.copyOf(profiles);
    }

    /** The settings the report was made with, so a reader can tell what "weak" meant. */
    public record Settings(double weakScore, int window, double suggestShare, int minDocuments) {

        static Settings of(LearningProperties.Fit fit) {
            return new Settings(fit.weakScore(), fit.window(), fit.suggestShare(), fit.minDocuments());
        }
    }

    /**
     * One profile's documents.
     *
     * @param meanAgreement over the documents that have an agreement; null when none has
     * @param weak          documents below the weak score
     */
    public record ProfileFit(UUID profileId, String name, int version, int documents, double meanScore,
                             @Nullable Double meanAgreement, int weak) {
    }

    /**
     * The most recent scored documents.
     *
     * @param documents scored documents in the window, at most {@code settings.window}
     * @param weakShare weak over documents; 0 for an empty window
     * @param weak      the weak documents, the most recent first
     */
    public record Recent(int documents, int weakCount, double weakShare, List<WeakDocument> weak) {

        public Recent {
            weak = List.copyOf(weak);
        }
    }

    public record WeakDocument(UUID documentId, String filename, UUID runId, @Nullable String profileName,
                               int profileVersion, double score, @Nullable Double agreement,
                               @Nullable Instant completedAt) {
    }

    /**
     * @param rows          the project's active documents with completed runs, the most recently completed first
     * @param openSessionId the project's open session, if any
     */
    public static ExtractionFit of(UUID projectId, @Nullable Instant since, List<FitRow> rows,
                                   LearningProperties.Fit settings, @Nullable UUID openSessionId) {
        List<FitRow> scored = rows.stream().filter(r -> r.score() != null).toList();

        Map<UUID, List<FitRow>> byProfile = new LinkedHashMap<>();
        for (FitRow r : scored) {
            if (r.profileId() != null) {
                byProfile.computeIfAbsent(r.profileId(), k -> new ArrayList<>()).add(r);
            }
        }
        List<ProfileFit> profiles = new ArrayList<>();
        byProfile.forEach((id, of) -> profiles.add(new ProfileFit(id, of.getFirst().profileName(),
                of.getFirst().profileVersion(), of.size(),
                of.stream().mapToDouble(FitRow::score).average().orElse(0),
                mean(of.stream().map(FitRow::agreement).filter(Objects::nonNull).toList()),
                (int) of.stream().filter(r -> r.score() < settings.weakScore()).count())));
        profiles.sort(Comparator.comparingInt(ProfileFit::documents).reversed().thenComparing(ProfileFit::name));

        List<FitRow> window = scored.subList(0, Math.min(settings.window(), scored.size()));
        List<WeakDocument> weak = window.stream().filter(r -> r.score() < settings.weakScore())
                .map(r -> new WeakDocument(r.documentId(), r.filename(), r.runId(), r.profileName(), r.profileVersion(),
                        r.score(), r.agreement(), r.completedAt()))
                .toList();
        double share = window.isEmpty() ? 0 : (double) weak.size() / window.size();
        Recent recent = new Recent(window.size(), weak.size(), share, weak);

        boolean suggested;
        String reason;
        if (openSessionId != null) {
            suggested = false;
            reason = "Learning session %s is open; its analysis shows how the samples fit.".formatted(openSessionId);
        } else if (window.size() < settings.minDocuments()) {
            suggested = false;
            reason = "%d scored documents; at least %d are needed before a learning session is suggested."
                    .formatted(window.size(), settings.minDocuments());
        } else if (share > settings.suggestShare()) {
            suggested = true;
            reason = ("%d of the last %d scored documents (%s) fit their profile weakly (score below %s), more than %s: "
                    + "a learning session on documents like them may find a better profile.")
                    .formatted(weak.size(), window.size(), percent(share), number(settings.weakScore()),
                            percent(settings.suggestShare()));
        } else {
            suggested = false;
            reason = "%d of the last %d scored documents (%s) fit their profile weakly; a session is suggested above %s."
                    .formatted(weak.size(), window.size(), percent(share), percent(settings.suggestShare()));
        }
        return new ExtractionFit(projectId, since, Settings.of(settings), rows.size(), rows.size() - scored.size(),
                profiles, recent, suggested, reason, openSessionId);
    }

    private static @Nullable Double mean(List<Double> values) {
        return values.isEmpty() ? null : values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private static String percent(double share) {
        return String.format(Locale.ROOT, "%.0f%%", share * 100);
    }

    private static String number(double d) {
        return String.format(Locale.ROOT, "%.2f", d);
    }
}
