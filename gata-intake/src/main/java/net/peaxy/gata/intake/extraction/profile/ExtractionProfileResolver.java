package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.DocumentProfileContext;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.RunProfileContext;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Decides which profile version structures a run (steps 320 and 400). The first rule that applies wins:
 *
 * <ol>
 * <li>{@link Source#RUN}: the version already recorded on the run, so a resumed or later step uses
 *     the same rules even if the choices below changed since.</li>
 * <li>{@link Source#DOCUMENT}: the document's own profile, set when a person knows better than the
 *     score for that file. It may be any visible profile, in the project's candidates or not.</li>
 * <li>{@link Source#PROJECT}: the project's only candidate. One candidate pins the project, so all
 *     its documents share a structure.</li>
 * <li>{@link Source#CANDIDATES}: the best-scoring of the project's candidates. People decide which
 *     profiles are reasonable for the project; the score only chooses between them.</li>
 * <li>{@link Source#AUTO}: the best-scoring profile visible to the customer, for a project without
 *     candidates.</li>
 * </ol>
 *
 * <p>Ties among scored profiles go to built-in generic, which assumes the least about a document.
 * Step 320, the first step that builds the structure, records the result on the run with
 * {@code RunRepository.setExtractionProfile}, so tables and chunks come from the same structure.
 *
 * <p><b>Uploaded images</b> ({@link #forUploadedImage}) have no content list, so rules 4 and 5,
 * which score candidates against one, cannot apply: rules 1 to 3 are tried, then
 * {@link Source#DEFAULT}, built-in generic. Scoring would choose generic anyway, as an image has no
 * headings to score and ties go to generic. For an image the profile sizes its one chunk and gives
 * step 600 the question settings of the project's document family.
 */
@Component
public class ExtractionProfileResolver {

    /** Which rule chose the profile; returned by the preview and the recommendation endpoints. */
    @Catalogued(name = "profileSource", description = "Which rule chose the extraction profile of a run or document.")
    public enum Source implements CodedValue {

        RUN("Recorded on the run",
                "The version the run already recorded, kept so its later steps use the same rules."),
        DOCUMENT("Document's own",
                "The profile set for this document."),
        PROJECT("Project's only candidate",
                "The project's single candidate profile, which pins every document."),
        CANDIDATES("Best of the candidates",
                "The best-scoring of the project's candidate profiles."),
        AUTO("Best visible",
                "The best-scoring profile visible to the customer, for a project without candidates."),
        /** Built-in {@value BuiltinProfiles#FALLBACK}, for an uploaded image with no document or pinned profile. */
        DEFAULT("Default",
                "Built-in generic, for an uploaded image without a document or pinned profile.");

        private final String label;
        private final String description;

        Source(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    public record Resolved(ProfileRow profile, PatternConventions conventions, Source source) {
    }

    private final ExtractionProfileRepository repository;
    private final ExtractionProfileService profiles;

    public ExtractionProfileResolver(ExtractionProfileRepository repository, ExtractionProfileService profiles) {
        this.repository = repository;
        this.profiles = profiles;
    }

    public Resolved forRun(UUID runId, ContentList list) {
        RunProfileContext ctx = repository.runProfileContext(runId)
                .orElseThrow(() -> new IllegalArgumentException("Run " + runId + " not found"));
        if (ctx.runProfileId() != null) {
            return resolved(profiles.row(ctx.runProfileId()), Source.RUN);
        }
        return choose(ctx.document(), list);
    }

    /**
     * The profile of a run whose upload is an image: the recorded one, the document's own, the
     * project's pinned one, else built-in generic. A project with several candidates gets generic
     * too: choosing among candidates needs a score, and a score needs a content list.
     */
    public Resolved forUploadedImage(UUID runId) {
        RunProfileContext ctx = repository.runProfileContext(runId)
                .orElseThrow(() -> new IllegalArgumentException("Run " + runId + " not found"));
        if (ctx.runProfileId() != null) {
            return resolved(profiles.row(ctx.runProfileId()), Source.RUN);
        }
        DocumentProfileContext doc = ctx.document();
        if (doc.documentProfileId() != null) {
            return resolved(profiles.row(doc.documentProfileId()), Source.DOCUMENT);
        }
        List<UUID> candidates = repository.projectCandidates(doc.projectId());
        if (candidates.size() == 1) {
            return resolved(profiles.row(candidates.getFirst()), Source.PROJECT);
        }
        return resolved(fallback(doc.customerId()), Source.DEFAULT);
    }

    /** The profile the document's next run would use: rules 2 to 5, without a recorded run profile. */
    public Resolved forDocument(UUID documentId, ContentList list) {
        DocumentProfileContext ctx = repository.documentProfileContext(documentId)
                .orElseThrow(() -> new IllegalArgumentException("Document " + documentId + " not found"));
        return choose(ctx, list);
    }

    /** The profile visible to the customer that structures this document best. */
    public Resolved best(UUID customerId, ContentList list) {
        return best(profiles.candidates(customerId), list, Source.AUTO);
    }

    private Resolved choose(DocumentProfileContext ctx, ContentList list) {
        if (ctx.documentProfileId() != null) {
            return resolved(profiles.row(ctx.documentProfileId()), Source.DOCUMENT);
        }
        List<UUID> candidates = repository.projectCandidates(ctx.projectId());
        return switch (candidates.size()) {
            case 0 -> best(ctx.customerId(), list);
            case 1 -> resolved(profiles.row(candidates.getFirst()), Source.PROJECT);
            default -> best(candidates.stream().map(profiles::row).toList(), list, Source.CANDIDATES);
        };
    }

    private Resolved best(List<ProfileRow> rows, ContentList list, Source source) {
        ProfileRow best = null;
        double bestScore = -1;
        for (ProfileRow row : ordered(rows)) {
            double score = ProfileEvaluation.of(list, profiles.conventions(row)).score().score();
            if (score > bestScore) { // strictly greater: the earlier candidate wins a tie
                best = row;
                bestScore = score;
            }
        }
        if (best == null) {
            throw new IllegalStateException("No extraction profiles are stored; built-in profiles are seeded at startup");
        }
        return resolved(best, source);
    }

    /** Newest stored version of built-in generic, as the customer sees the built-in profiles. */
    private ProfileRow fallback(UUID customerId) {
        return profiles.candidates(customerId).stream()
                .filter(r -> r.builtin() && BuiltinProfiles.FALLBACK.equals(r.name()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Built-in profile " + BuiltinProfiles.FALLBACK
                        + " is not stored; built-in profiles are seeded at startup"));
    }

    private Resolved resolved(ProfileRow row, Source source) {
        return new Resolved(row, profiles.conventions(row), source);
    }

    /**
     * Built-in profiles first, in {@link BuiltinProfiles#NAMES} order, then the customer's by name, so
     * ties go to generic, which assumes the least about a document. Public because a learning
     * analysis ranks profiles in the same order, so its ties fall the way the resolver's do.
     */
    public static List<ProfileRow> ordered(List<ProfileRow> rows) {
        return rows.stream()
                .sorted(Comparator.comparing((ProfileRow r) -> !r.builtin())
                        .thenComparing(r -> {
                            int i = BuiltinProfiles.NAMES.indexOf(r.name());
                            return r.builtin() && i >= 0 ? i : Integer.MAX_VALUE;
                        })
                        .thenComparing(ProfileRow::name))
                .toList();
    }
}
