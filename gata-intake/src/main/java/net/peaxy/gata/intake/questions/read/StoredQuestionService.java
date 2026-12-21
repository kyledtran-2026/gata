package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.questions.read.StoredQuestionRepository.DocumentRef;
import net.peaxy.gata.intake.questions.read.StoredQuestionRepository.PageRows;
import net.peaxy.gata.intake.questions.settings.QuestionSettings;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;

/**
 * Stored questions for building test sets: a seeded sample of a project, and a document's
 * questions page by page with a summary first. Read only.
 *
 * <p>Parameters are checked before anything is read, so a bad request costs no query. Access to
 * the project or document in the path is decided before the service is called ({@code @Access});
 * the service checks what the path cannot: that documents and runs named in parameters belong to
 * the project or document in the path.
 */
@Service
public class StoredQuestionService {

    public static final int DEFAULT_N = 50;
    public static final int MAX_N = 1000;
    public static final int DEFAULT_LIMIT = 500;
    /** A large manual has about 10,000 questions; 2,000 keeps a page to a few hundred kilobytes. */
    public static final int MAX_LIMIT = 2000;
    /** As many as a chunk can have, so the default reads every stored question. */
    public static final int MAX_QUESTION_NO = QuestionSettings.MAX_PER_CHUNK;

    /**
     * Seeds the server picks are below 2^53, the largest integer a JavaScript number holds exactly.
     * A seed read back by a UI and sent again must draw the same sample, and a larger long would
     * come back rounded. A seed the caller sends may be any long.
     */
    static final long PICKED_SEED_BOUND = 1L << 53;

    /**
     * The sample parameters as given; null means the default.
     *
     * @param kinds chunk kind names, any case
     */
    public record SampleRequest(@Nullable Integer n, @Nullable Long seed, @Nullable List<String> kinds,
                                @Nullable Integer maxQuestionNo, @Nullable Boolean distinctChunks,
                                @Nullable List<UUID> documentIds) {
    }

    private final StoredQuestionRepository repository;
    private final LongSupplier seeds;

    @Autowired
    public StoredQuestionService(StoredQuestionRepository repository) {
        this(repository, () -> RandomGenerator.getDefault().nextLong(PICKED_SEED_BOUND));
    }

    /** With a seed source of the test's choosing. */
    StoredQuestionService(StoredQuestionRepository repository, LongSupplier seeds) {
        this.repository = repository;
        this.seeds = seeds;
    }

    public QuestionSample sample(UUID projectId, SampleRequest request) {
        int n = range("n", request.n(), DEFAULT_N, 1, MAX_N);
        int maxQuestionNo = range("maxQuestionNo", request.maxQuestionNo(), MAX_QUESTION_NO, 1, MAX_QUESTION_NO);
        Set<ChunkKind> kinds = kinds(request.kinds());
        List<UUID> documentIds = request.documentIds() == null ? List.of()
                : request.documentIds().stream().filter(Objects::nonNull).distinct().toList();
        // One question per chunk unless asked otherwise: several paraphrases of one chunk are one test.
        boolean distinctChunks = request.distinctChunks() == null || request.distinctChunks();
        long seed = request.seed() != null ? request.seed() : seeds.getAsLong();

        if (!repository.projectActive(projectId)) {
            throw new QuestionReadException.NotFound("Project " + projectId + " not found");
        }
        List<UUID> foreign = repository.notInProject(projectId, documentIds);
        if (!foreign.isEmpty()) {
            // Says only that they are not this project's, never whether they exist elsewhere.
            throw new QuestionReadException.Invalid("documentIds are not documents of project " + projectId + ": " + foreign);
        }

        List<StoredQuestion> questions = repository.sample(projectId,
                new SampleQuery(seed, n, kinds, maxQuestionNo, distinctChunks, documentIds));
        return new QuestionSample(projectId, seed, n, maxQuestionNo, distinctChunks,
                kinds.stream().sorted().toList(), documentIds, questions.size(), questions);
    }

    /**
     * One page of the document's questions. Without {@code after}, the run is {@code runId} or the
     * active run. With it, the run is the cursor's, so every page of an export comes from the run it
     * began on even if another run became active meanwhile; a {@code runId} that differs is refused.
     */
    public QuestionPage page(UUID documentId, @Nullable UUID runId, @Nullable String after, @Nullable Integer limit) {
        int size = range("limit", limit, DEFAULT_LIMIT, 1, MAX_LIMIT);
        QuestionCursor cursor = after == null || after.isBlank() ? null : QuestionCursor.decode(after);
        DocumentRef document = document(documentId);

        UUID run;
        if (cursor != null) {
            if (runId != null && !runId.equals(cursor.runId())) {
                throw new QuestionReadException.Invalid(
                        "after continues run " + cursor.runId() + ", not runId " + runId + "; leave runId out when paging");
            }
            run = requireRunOf(cursor.runId(), document);
        } else {
            run = resolveRun(runId, document);
        }

        PageRows rows = repository.page(run, cursor == null ? QuestionPosition.START : cursor.after(), size);
        String next = rows.more() ? new QuestionCursor(run, rows.questions().getLast().position()).encode() : null;
        return new QuestionPage(documentId, document.projectId(), run, run.equals(document.activeRunId()),
                rows.questions(), next);
    }

    /** What a run of the document holds in questions: {@code runId}, or the active run. */
    public QuestionSummary summary(UUID documentId, @Nullable UUID runId) {
        DocumentRef document = document(documentId);
        UUID run = resolveRun(runId, document);
        return repository.summary(documentId, run, run.equals(document.activeRunId()));
    }

    private DocumentRef document(UUID documentId) {
        return repository.document(documentId)
                .orElseThrow(() -> new QuestionReadException.NotFound("Document " + documentId + " not found"));
    }

    private UUID resolveRun(@Nullable UUID runId, DocumentRef document) {
        if (runId != null) {
            return requireRunOf(runId, document);
        }
        if (document.activeRunId() == null) {
            throw new QuestionReadException.NotFound("Document " + document.documentId()
                    + " has no completed run yet; pass runId to read a run in progress");
        }
        return document.activeRunId();
    }

    private UUID requireRunOf(UUID runId, DocumentRef document) {
        if (!repository.runOfDocument(runId, document.documentId())) {
            throw new QuestionReadException.Invalid("Run " + runId + " is not a run of document " + document.documentId());
        }
        return runId;
    }

    /** Kind names in any case; blanks from a trailing comma are skipped. Empty means every kind. */
    static Set<ChunkKind> kinds(@Nullable List<String> names) {
        Set<ChunkKind> kinds = EnumSet.noneOf(ChunkKind.class);
        if (names == null) {
            return kinds;
        }
        for (String name : names) {
            if (name == null || name.isBlank()) {
                continue;
            }
            try {
                kinds.add(ChunkKind.valueOf(name.strip().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new QuestionReadException.Invalid("kinds: unknown chunk kind '" + name.strip() + "'; one of "
                        + Arrays.toString(ChunkKind.values()));
            }
        }
        return kinds;
    }

    private static int range(String name, @Nullable Integer value, int fallback, int min, int max) {
        int v = value == null ? fallback : value;
        if (v < min || v > max) {
            throw new QuestionReadException.Invalid(name + " must be between " + min + " and " + max);
        }
        return v;
    }
}
