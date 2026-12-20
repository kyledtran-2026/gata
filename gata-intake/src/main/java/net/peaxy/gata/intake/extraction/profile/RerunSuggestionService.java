package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.CompletedDocument;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ProfileSummary;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Which completed documents of a project would get another extraction profile on their next run
 * (claude/extraction-learning-plan.md, stage 8). A completed run keeps the profile it recorded, so
 * a project whose candidates changed (after a learning session, or by hand) keeps the old structure
 * for its completed documents until a person refreshes them; this lists the ones that would change,
 * with both profiles' scores, so the person can decide which are worth the work.
 *
 * <p>The new profile is resolved as the steps would resolve it without the run's recorded one
 * ({@link ExtractionProfileResolver#forDocument}), so the document's own profile, a single
 * candidate, or the best scoring of several decides, as it will on the refresh. Each document is
 * built with its candidates, about half a second per profile, so the list is paged: a page of 50
 * documents with three candidates takes about a minute.
 *
 * <p>Nothing is refreshed here. Each suggestion names the step to refresh from: the first step of
 * the run's list that builds the structure, since only a refresh from there resolves the profile
 * again ({@link RunRefreshRepository#request}).
 */
@Service
public class RerunSuggestionService {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    /**
     * One document that would change.
     *
     * @param source        which rule chose the new profile
     * @param recordedScore the recorded profile's score on the document
     * @param nextScore     the new profile's score on the document
     * @param fromStep      the step to refresh the run from for the new profile to be used
     */
    public record Suggestion(UUID documentId, String filename, UUID runId, ProfileSummary recorded,
                             ProfileSummary next, ExtractionProfileResolver.Source source, double recordedScore,
                             double nextScore, Step fromStep) {
    }

    /**
     * One page of the project's completed documents.
     *
     * @param checked     documents looked at on this page
     * @param more        documents follow; ask again from {@code offset + checked}
     * @param suggestions the documents of the page that would get another profile
     * @param notes       documents that could not be checked, and why
     */
    public record Suggestions(UUID projectId, int offset, int checked, boolean more, List<Suggestion> suggestions,
                              List<String> notes) {

        public Suggestions {
            suggestions = List.copyOf(suggestions);
            notes = List.copyOf(notes);
        }
    }

    private final ExtractionProfileRepository repository;
    private final ExtractionProfileService profiles;
    private final ExtractionProfileResolver resolver;
    private final ContentLists contentLists;

    public RerunSuggestionService(ExtractionProfileRepository repository, ExtractionProfileService profiles,
                                  ExtractionProfileResolver resolver, ContentLists contentLists) {
        this.repository = repository;
        this.profiles = profiles;
        this.resolver = resolver;
        this.contentLists = contentLists;
    }

    /**
     * @param offset documents to skip, by file name
     * @param limit  documents to check, {@value #DEFAULT_LIMIT} when null, at most {@value #MAX_LIMIT}
     */
    public Suggestions suggest(UUID projectId, @Nullable Integer offset, @Nullable Integer limit) {
        if (repository.projectCustomer(projectId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
        int from = Math.max(0, offset == null ? 0 : offset);
        int n = Math.clamp(limit == null ? DEFAULT_LIMIT : limit, 1, MAX_LIMIT);
        // One more than asked, to know whether another page follows without counting.
        List<CompletedDocument> page = repository.completedDocuments(projectId, from, n + 1);
        boolean more = page.size() > n;
        List<CompletedDocument> documents = more ? page.subList(0, n) : page;

        List<Suggestion> suggestions = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (CompletedDocument d : documents) {
            Step fromStep = RunRefreshRepository.profileStep(d.steps());
            if (d.runProfileId() == null || fromStep == null) {
                continue; // no step of the run built a structure: there is no profile to change
            }
            // One document's content list in memory at a time; they can be tens of megabytes.
            ContentList list = contentLists.load(d.runPrefix()).orElse(null);
            if (list == null) {
                notes.add(d.filename() + ": its parsing output is no longer stored, so it cannot be checked");
                continue;
            }
            ExtractionProfileResolver.Resolved next = resolver.forDocument(d.documentId(), list);
            if (next.profile().id().equals(d.runProfileId())) {
                continue;
            }
            ProfileRow recorded = profiles.row(d.runProfileId());
            suggestions.add(new Suggestion(d.documentId(), d.filename(), d.runId(), ProfileSummary.of(recorded),
                    ProfileSummary.of(next.profile()), next.source(),
                    ProfileEvaluation.of(list, profiles.conventions(recorded)).score().score(),
                    ProfileEvaluation.of(list, next.conventions()).score().score(), fromStep));
        }
        return new Suggestions(projectId, from, documents.size(), more, suggestions, notes);
    }
}
