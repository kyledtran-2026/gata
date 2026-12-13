package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.DocumentProfileContext;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.RunProfileContext;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Decides which profile version structures a run (steps 27 and 30). The first rule that applies wins:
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
 * Step 27, the first step that builds the structure, records the result on the run with
 * {@code RunRepository.setExtractionProfile}, so tables and chunks come from the same structure.
 */
@Component
public class ExtractionProfileResolver {

    public enum Source {
        RUN,
        DOCUMENT,
        PROJECT,
        CANDIDATES,
        AUTO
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

    private Resolved resolved(ProfileRow row, Source source) {
        return new Resolved(row, profiles.conventions(row), source);
    }

    /**
     * Built-in profiles first, in {@link BuiltinProfiles#NAMES} order, then the customer's by name, so
     * ties go to generic, which assumes the least about a document.
     */
    static List<ProfileRow> ordered(List<ProfileRow> rows) {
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
