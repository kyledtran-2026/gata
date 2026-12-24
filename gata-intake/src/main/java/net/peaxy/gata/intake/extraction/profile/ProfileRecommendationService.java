package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.chunking.TextRepairInputSource;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ParsedDocument;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ProfileSummary;
import net.peaxy.gata.intake.extraction.structure.Diagnostic;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Recommends a profile for a project from its parsed sample documents, and previews what a
 * profile makes of one document.
 *
 * <p>Every profile the customer may use (built-in and the customer's own, newest versions) is run
 * on every sample and scored with {@link ProfileEvaluation}, whether or not it is among the project's
 * candidates, because the ranking is how a person decides which profiles to make candidates. Samples
 * count equally, because the question is which family the documents belong to, not which document
 * is longest. The score ranks candidates; the outline agreement beside it shows whether the top
 * levels match the documents' own page labels and contents, which the score cannot see; the
 * outlines in the preview are what a person checks before choosing.
 *
 * <p>Work is CPU-bound and runs in the request: about half a second per document and profile, so
 * a sample of 10 documents and 3 profiles takes some 15 seconds.
 *
 * <p>The previews build the document with its text-repair inputs ({@link TextRepairInputSource}:
 * letter-spacing repair, project words, spacing and split-word decisions), so their outline shows the
 * headings a run would store. The recommendation builds every sample under every profile to compare
 * scores, and leaves the repair out: it would multiply that cost and the comparison does not need it.
 */
@Service
public class ProfileRecommendationService {

    static final int DEFAULT_SAMPLE = 10;
    static final int MAX_SAMPLE = 50;
    /** Scores closer than this are reported as a close call. */
    static final double CLOSE_MARGIN = 0.05;
    /** Below this best score no profile fits well and a new one is worth writing. */
    static final double WEAK_SCORE = 0.5;
    static final int MAX_OUTLINE_LINES = 2_000;

    /**
     * @param projectCandidates the project's candidate profiles now; empty when any visible profile may be used
     * @param ranked            every visible profile, best first
     */
    public record Recommendation(UUID projectId, List<ProfileSummary> projectCandidates, List<SampleDocument> sample,
                                 List<RankedProfile> ranked, List<String> notes) {
    }

    public record SampleDocument(UUID documentId, String filename) {
    }

    /**
     * A profile's mean measures over the sample, and its score per document.
     *
     * @param projectCandidate   the profile is one of the project's candidates
     * @param pageLabelAgreement mean over the samples with chapter-page labels; null when none has them
     * @param contentsAgreement  mean over the samples with a table of contents; null when none has one
     */
    public record RankedProfile(ProfileSummary profile, boolean projectCandidate, double score, double numberedShare,
                                double sequenceShare, double largestShare, double emptyShare,
                                @Nullable Double pageLabelAgreement, @Nullable Double contentsAgreement,
                                List<DocumentScore> documents) {
    }

    /**
     * @param pageLabelAgreement labelled pages whose chapter matches; null when the document has too few labels
     * @param contentsAgreement  contents entries found as headings; null when the document has too few
     */
    public record DocumentScore(UUID documentId, String filename, double score, int sections, int numberedSections,
                                @Nullable Double pageLabelAgreement, @Nullable Double contentsAgreement) {
    }

    /**
     * What a profile makes of one document: its score, its outline agreement, its section outline,
     * and diagnostics.
     *
     * @param source which rule chose the profile, as for the document's next run; null when the request named it
     */
    public record Preview(UUID documentId, String filename, ProfileSummary profile,
                          ExtractionProfileResolver.@Nullable Source source, ProfileScore score,
                          OutlineAgreement agreement, List<String> outline, List<String> diagnostics) {
    }

    /**
     * What a profile that is not stored makes of one document: a profile being edited, or one a
     * learning session proposes. The same measures as {@link Preview}, with the profile's name in
     * place of a stored version.
     */
    public record DraftPreview(UUID documentId, String filename, String profileName, ProfileScore score,
                               OutlineAgreement agreement, List<String> outline, List<String> diagnostics) {
    }

    /** Thread-safe once built; no Spring bean exists for YAML. */
    private static final YAMLMapper YAML = new YAMLMapper();

    private final ExtractionProfileRepository repository;
    private final ExtractionProfileService profiles;
    private final ContentLists contentLists;
    private final ExtractionProfileResolver resolver;
    private final TextRepairInputSource textRepairInputs;

    public ProfileRecommendationService(ExtractionProfileRepository repository, ExtractionProfileService profiles,
                                        ContentLists contentLists, ExtractionProfileResolver resolver,
                                        TextRepairInputSource textRepairInputs) {
        this.repository = repository;
        this.profiles = profiles;
        this.contentLists = contentLists;
        this.resolver = resolver;
        this.textRepairInputs = textRepairInputs;
    }

    public Recommendation recommend(UUID projectId, @Nullable Integer sampleSize) {
        UUID customerId = repository.projectCustomer(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found"));
        int n = Math.clamp(sampleSize == null ? DEFAULT_SAMPLE : sampleSize, 1, MAX_SAMPLE);
        List<ParsedDocument> docs = repository.parsedDocuments(projectId, n);
        if (docs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No document of project " + projectId
                    + " has been parsed yet. Upload samples (with the project held after step 200) and wait for parsing.");
        }
        List<ProfileRow> candidates = ExtractionProfileResolver.ordered(profiles.candidates(customerId));
        Map<UUID, List<DocumentScore>> perProfile = new LinkedHashMap<>();
        Map<UUID, List<ProfileScore>> scores = new LinkedHashMap<>();
        candidates.forEach(c -> {
            perProfile.put(c.id(), new ArrayList<>());
            scores.put(c.id(), new ArrayList<>());
        });
        List<SampleDocument> sample = new ArrayList<>();
        for (ParsedDocument doc : docs) {
            // One document's content list in memory at a time; they can be tens of megabytes.
            ContentList list = contentLists.load(doc.runPrefix()).orElse(null);
            if (list == null) {
                continue; // output removed since parsing; the sample just gets smaller
            }
            sample.add(new SampleDocument(doc.documentId(), doc.filename()));
            for (ProfileRow c : candidates) {
                ProfileEvaluation eval = ProfileEvaluation.of(list, profiles.conventions(c));
                ProfileScore s = eval.score();
                scores.get(c.id()).add(s);
                perProfile.get(c.id()).add(new DocumentScore(doc.documentId(), doc.filename(), s.score(), s.sections(),
                        s.numberedSections(), share(eval.agreement().pageLabels()),
                        share(eval.agreement().contents())));
            }
        }
        if (sample.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "MinerU output of the parsed documents is no longer stored");
        }
        List<UUID> projectCandidates = repository.projectCandidates(projectId);
        List<RankedProfile> ranked = candidates.stream()
                .map(c -> ranked(ProfileSummary.of(c), projectCandidates.contains(c.id()), scores.get(c.id()),
                        perProfile.get(c.id())))
                .sorted(Comparator.comparingDouble(RankedProfile::score).reversed()) // stable: ties keep generic first
                .toList();
        List<ProfileSummary> current = projectCandidates.stream().map(profiles::row).map(ProfileSummary::of).toList();
        return new Recommendation(projectId, current, sample, ranked, notes(ranked, !projectCandidates.isEmpty()));
    }

    public Preview preview(UUID documentId, @Nullable UUID profileId) {
        Loaded loaded = load(documentId);
        UUID customerId = loaded.customerId();
        ParsedDocument doc = loaded.doc();
        ContentList list = loaded.list();

        ProfileRow row;
        ExtractionProfileResolver.Source source;
        if (profileId != null) {
            row = profiles.requireVisible(profileId, customerId);
            source = null;
        } else {
            ExtractionProfileResolver.Resolved resolved = resolver.forDocument(documentId, list);
            row = resolved.profile();
            source = resolved.source();
        }
        ProfileEvaluation eval = ProfileEvaluation.of(list, profiles.conventions(row),
                textRepairInputs.forDocument(documentId));
        return new Preview(documentId, doc.filename(), ProfileSummary.of(row), source, eval.score(), eval.agreement(),
                outline(eval.document()),
                eval.document().diagnostics().stream().map(d -> describe(eval.document(), d)).toList());
    }

    /**
     * The preview of a profile given as YAML and not stored. The YAML is checked as a save would
     * check it, so an invalid profile is refused with every problem.
     */
    public DraftPreview previewDraft(UUID documentId, String yaml) {
        if (yaml == null || yaml.isBlank()) {
            throw new ExtractionProfileException.Invalid(List.of("the profile is empty"));
        }
        if (yaml.length() > ExtractionProfileService.MAX_SOURCE_CHARS) {
            throw new ExtractionProfileException.Invalid(List.of("the profile is longer than "
                    + ExtractionProfileService.MAX_SOURCE_CHARS + " characters"));
        }
        ExtractionProfile profile = ProfileParser.parseYaml(yaml, YAML);
        Loaded loaded = load(documentId);
        ProfileEvaluation eval = ProfileEvaluation.of(loaded.list(), new PatternConventions(profile),
                textRepairInputs.forDocument(documentId));
        return new DraftPreview(documentId, loaded.doc().filename(), profile.name(), eval.score(), eval.agreement(),
                outline(eval.document()),
                eval.document().diagnostics().stream().map(d -> describe(eval.document(), d)).toList());
    }

    // ---------------------------------------------------------------- helpers

    /** A parsed document with its customer and content list. */
    private record Loaded(UUID customerId, ParsedDocument doc, ContentList list) {
    }

    private Loaded load(UUID documentId) {
        UUID projectId = repository.documentProject(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " not found"));
        UUID customerId = repository.projectCustomer(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " not found"));
        ParsedDocument doc = repository.parsedDocument(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Document " + documentId + " has not been parsed yet"));
        ContentList list = contentLists.load(doc.runPrefix())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "MinerU output of document " + documentId + " is no longer stored"));
        return new Loaded(customerId, doc, list);
    }

    private static RankedProfile ranked(ProfileSummary profile, boolean projectCandidate, List<ProfileScore> scores,
                                        List<DocumentScore> docs) {
        return new RankedProfile(profile, projectCandidate,
                mean(scores, ProfileScore::score), mean(scores, ProfileScore::numberedShare),
                mean(scores, ProfileScore::sequenceShare), mean(scores, ProfileScore::largestShare),
                mean(scores, ProfileScore::emptyShare),
                meanPresent(docs, DocumentScore::pageLabelAgreement), meanPresent(docs, DocumentScore::contentsAgreement),
                List.copyOf(docs));
    }

    private static double mean(List<ProfileScore> scores, ToDoubleFunction<ProfileScore> f) {
        return scores.stream().mapToDouble(f).average().orElse(0);
    }

    /** Mean of the values present; null when no document has one, so "not measurable" is not shown as 0. */
    private static @Nullable Double meanPresent(List<DocumentScore> docs, Function<DocumentScore, @Nullable Double> f) {
        var values = docs.stream().map(f).filter(Objects::nonNull).mapToDouble(Double::doubleValue).summaryStatistics();
        return values.getCount() == 0 ? null : values.getAverage();
    }

    private static @Nullable Double share(OutlineAgreement.@Nullable Measure measure) {
        return measure == null ? null : measure.share();
    }

    private static List<String> notes(List<RankedProfile> ranked, boolean projectHasCandidates) {
        List<String> notes = new ArrayList<>();
        RankedProfile best = ranked.getFirst();
        if (best.score() < WEAK_SCORE) {
            notes.add("No profile fits these documents well (best score %.2f). Compare the previews; a new profile may be needed."
                    .formatted(best.score()));
        }
        if (ranked.size() > 1 && best.score() - ranked.get(1).score() < CLOSE_MARGIN) {
            notes.add("%s and %s score within %.2f of each other; compare their previews before choosing."
                    .formatted(best.profile().name(), ranked.get(1).profile().name(), CLOSE_MARGIN));
        }
        if (projectHasCandidates && !best.projectCandidate()) {
            notes.add("%s scores best but is not one of the project's candidates, so extraction will not use it."
                    .formatted(best.profile().name()));
        }
        return notes;
    }

    /** One line per section: indentation, kind, heading, unit count, first page label. */
    private static List<String> outline(StructuredDocument doc) {
        List<String> lines = new ArrayList<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            Section s = path.section();
            if (s.kind() == SectionKind.ROOT) {
                continue;
            }
            if (lines.size() == MAX_OUTLINE_LINES) {
                lines.add("... (outline truncated)");
                break;
            }
            String page = s.units().isEmpty() ? "" : ", p. " + doc.pageLabel(s.units().getFirst().firstPage());
            lines.add("  ".repeat(path.ancestors().size()) + s.heading() + "  [" + s.kind().name().toLowerCase()
                    + (s.synthetic() ? ", from page labels" : "") + ", " + s.units().size() + " units" + page + "]");
        }
        return lines;
    }

    private static String describe(StructuredDocument doc, Diagnostic d) {
        return d.code() + (d.ref() == null ? "" : " (p. " + doc.pageLabel(d.ref().pageIdx()) + ")") + ": " + d.message();
    }
}
