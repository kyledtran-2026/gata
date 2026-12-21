package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Reads stored questions for test sets: a seeded sample of a project's active questions, a run's
 * questions page by page, and a run's question counts. Nothing here writes.
 *
 * <p>Every read joins a question to its set for the model and prompt version. A FAILED set holds no
 * questions, so the join never yields one; the summary counts FAILED sets on their own.
 */
@Repository
public class StoredQuestionRepository {

    /**
     * A document that is readable: its project and customer are not soft deleted. A retired
     * document stays readable; its chunks are inactive, so the sample leaves it out by itself.
     *
     * @param activeRunId null until the document's first run completes
     */
    public record DocumentRef(UUID documentId, UUID projectId, String fileName, @Nullable UUID activeRunId) {
    }

    /** One page of a run's questions, and whether any follow it. */
    public record PageRows(List<StoredQuestion> questions, boolean more) {

        public PageRows {
            questions = List.copyOf(questions);
        }
    }

    /** The columns every question read returns, with aliases {@link #ROW} reads by. */
    private static final String COLUMNS = """
            c.id AS chunk_id, c.document_id, d.original_filename, c.ordinal, c.kind, c.section_path, c.page_labels,
            q.question_no, q.question, s.model, s.prompt_version""";

    private static final RowMapper<StoredQuestion> ROW = (rs, n) -> new StoredQuestion(
            rs.getObject("chunk_id", UUID.class), rs.getObject("document_id", UUID.class),
            rs.getString("original_filename"), rs.getInt("ordinal"), ChunkKind.valueOf(rs.getString("kind")),
            rs.getString("section_path"), strings(rs.getArray("page_labels")), rs.getInt("question_no"),
            rs.getString("question"), rs.getString("model"), rs.getString("prompt_version"));

    private final JdbcClient jdbc;

    public StoredQuestionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Up to {@code n} of the project's active questions, drawn by the query's seed.
     *
     * <p>Every draw is an md5 of the seed and the row's key, never {@code random()}: the same seed
     * over the same stored questions returns the same rows in the same order, so a test set can be
     * made again from its seed. The separators keep seed 1 with chunk "2..." apart from seed 12.
     *
     * <p>With {@code distinctChunks}, chunks are ordered by a draw of their own and each brings its
     * question with the lowest question draw. Ordering chunks by their best question's draw instead
     * would favour chunks with more questions (the least of ten draws is lower than the least of
     * three), and a sample should not lean towards the kinds that get more questions.
     *
     * <p>The chunk side is read through {@code gata_chunks_project_active_ix}; the questions of each
     * chunk through their primary key.
     */
    public List<StoredQuestion> sample(UUID projectId, SampleQuery query) {
        return jdbc.sql("""
                        WITH picked AS (
                            SELECT q.chunk_id, q.question_no,
                                   md5(:seed || ':' || q.chunk_id::text) AS chunk_draw,
                                   md5(:seed || ':' || q.chunk_id::text || ':' || q.question_no) AS question_draw,
                                   row_number() OVER (
                                       PARTITION BY q.chunk_id
                                       ORDER BY md5(:seed || ':' || q.chunk_id::text || ':' || q.question_no),
                                                q.question_no) AS rn
                            FROM gata_chunks c
                            JOIN gata_chunk_questions q ON q.chunk_id = c.id
                            WHERE c.project_id = :projectId
                              AND c.active
                              AND q.question_no <= :maxQuestionNo
                              AND (cardinality(CAST(:kinds AS text[])) = 0
                                   OR c.kind = ANY (CAST(:kinds AS text[])))
                              AND (cardinality(CAST(:documents AS uuid[])) = 0
                                   OR c.document_id = ANY (CAST(:documents AS uuid[])))
                        )
                        SELECT %s
                        FROM picked p
                        JOIN gata_chunk_questions q ON q.chunk_id = p.chunk_id AND q.question_no = p.question_no
                        JOIN gata_chunks c ON c.id = p.chunk_id
                        JOIN gata_chunk_question_sets s ON s.chunk_id = p.chunk_id
                        JOIN gata_documents d ON d.id = c.document_id
                        WHERE p.rn = 1 OR NOT :distinctChunks
                        ORDER BY CASE WHEN :distinctChunks THEN p.chunk_draw ELSE p.question_draw END,
                                 p.chunk_id, p.question_no
                        LIMIT :n
                        """.formatted(COLUMNS))
                .param("projectId", projectId)
                .param("seed", Long.toString(query.seed()))
                .param("maxQuestionNo", query.maxQuestionNo())
                .param("kinds", arrayLiteral(query.kinds().stream().map(ChunkKind::code).sorted().toList()))
                .param("documents", arrayLiteral(query.documentIds().stream().map(UUID::toString).toList()))
                .param("distinctChunks", query.distinctChunks())
                .param("n", query.n())
                .query(ROW)
                .list();
    }

    /**
     * Up to {@code limit} questions of the run after {@code after}, in chunk order and then question
     * order, and whether more follow.
     *
     * <p>{@code c.ordinal >= :afterOrdinal} repeats part of the row comparison on purpose: the row
     * comparison spans two tables and cannot bound an index scan, while this bounds the read of
     * {@code gata_chunks_ordinal_uk} to start at the page. One row past the limit is read so the
     * caller knows whether to hand out a cursor, without a count.
     */
    public PageRows page(UUID runId, QuestionPosition after, int limit) {
        List<StoredQuestion> rows = jdbc.sql("""
                        SELECT %s
                        FROM gata_chunks c
                        JOIN gata_chunk_questions q ON q.chunk_id = c.id
                        JOIN gata_chunk_question_sets s ON s.chunk_id = c.id
                        JOIN gata_documents d ON d.id = c.document_id
                        WHERE c.ingestion_run_id = :runId
                          AND c.ordinal >= :afterOrdinal
                          AND (c.ordinal, q.question_no) > (:afterOrdinal, :afterQuestionNo)
                        ORDER BY c.ordinal, q.question_no
                        LIMIT :fetch
                        """.formatted(COLUMNS))
                .param("runId", runId)
                .param("afterOrdinal", after.ordinal())
                .param("afterQuestionNo", after.questionNo())
                .param("fetch", limit + 1)
                .query(ROW)
                .list();
        boolean more = rows.size() > limit;
        return new PageRows(more ? rows.subList(0, limit) : rows, more);
    }

    /**
     * The run's question counts. Questions are counted from {@code gata_chunk_questions}, not from
     * the sets' {@code generated}, so a set trimmed to fewer questions counts what it holds now.
     * The count per chunk is a lateral read by primary key, not an aggregate over every question.
     */
    public QuestionSummary summary(UUID documentId, UUID runId, boolean activeRun) {
        Map<ChunkKind, QuestionSummary.KindCount> byKind = new EnumMap<>(ChunkKind.class);
        jdbc.sql("""
                        SELECT c.kind,
                               count(*) AS chunks,
                               count(*) FILTER (WHERE s.status = :done) AS with_questions,
                               coalesce(sum(q.n), 0) AS questions,
                               count(*) FILTER (WHERE s.status = :failed) AS failed_sets
                        FROM gata_chunks c
                        LEFT JOIN gata_chunk_question_sets s ON s.chunk_id = c.id
                        LEFT JOIN LATERAL (
                            SELECT count(*) AS n FROM gata_chunk_questions x WHERE x.chunk_id = c.id
                        ) q ON true
                        WHERE c.ingestion_run_id = :runId
                        GROUP BY c.kind
                        """)
                .param("runId", runId)
                .param("done", GenerationStatus.DONE.code())
                .param("failed", GenerationStatus.FAILED.code())
                .query(rs -> {
                    byKind.put(ChunkKind.valueOf(rs.getString("kind")), new QuestionSummary.KindCount(
                            rs.getInt("chunks"), rs.getInt("with_questions"), rs.getInt("questions"),
                            rs.getInt("failed_sets")));
                });

        Map<Integer, Integer> byQuestionNo = new TreeMap<>();
        jdbc.sql("""
                        SELECT q.question_no, count(*) AS questions
                        FROM gata_chunks c
                        JOIN gata_chunk_questions q ON q.chunk_id = c.id
                        WHERE c.ingestion_run_id = :runId
                        GROUP BY q.question_no
                        """)
                .param("runId", runId)
                .query(rs -> {
                    byQuestionNo.put(rs.getInt("question_no"), rs.getInt("questions"));
                });

        List<QuestionSummary.ModelCount> models = jdbc.sql("""
                        SELECT model, prompt_version, count(*) AS sets
                        FROM gata_chunk_question_sets
                        WHERE ingestion_run_id = :runId AND status = :done
                        GROUP BY model, prompt_version
                        ORDER BY sets DESC, model, prompt_version
                        """)
                .param("runId", runId)
                .param("done", GenerationStatus.DONE.code())
                .query((rs, n) -> new QuestionSummary.ModelCount(rs.getString("model"), rs.getString("prompt_version"),
                        rs.getInt("sets")))
                .list();

        Collection<QuestionSummary.KindCount> kinds = byKind.values();
        return new QuestionSummary(documentId, runId, activeRun,
                kinds.stream().mapToInt(QuestionSummary.KindCount::chunks).sum(),
                kinds.stream().mapToInt(QuestionSummary.KindCount::chunksWithQuestions).sum(),
                kinds.stream().mapToInt(QuestionSummary.KindCount::questions).sum(),
                kinds.stream().mapToInt(QuestionSummary.KindCount::failedSets).sum(),
                byKind, byQuestionNo, models);
    }

    /** The document, if it and its project and customer are readable. */
    public Optional<DocumentRef> document(UUID documentId) {
        return jdbc.sql("""
                        SELECT d.id, d.project_id, d.original_filename, d.active_run_id
                        FROM gata_documents d
                        JOIN gata_projects p ON p.id = d.project_id
                        JOIN gata_customers cu ON cu.id = p.customer_id
                        WHERE d.id = :id AND p.deleted_at IS NULL AND cu.deleted_at IS NULL
                        """)
                .param("id", documentId)
                .query((rs, n) -> new DocumentRef(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                        rs.getString("original_filename"), rs.getObject("active_run_id", UUID.class)))
                .optional();
    }

    /** Whether the run is a run of the document, through its version. */
    public boolean runOfDocument(UUID runId, UUID documentId) {
        return jdbc.sql("""
                        SELECT EXISTS (
                            SELECT 1 FROM gata_ingestion_runs r
                            JOIN gata_document_versions v ON v.id = r.version_id
                            WHERE r.id = :runId AND v.document_id = :documentId)
                        """)
                .param("runId", runId)
                .param("documentId", documentId)
                .query(Boolean.class)
                .single();
    }

    /** Whether the project and its customer are not soft deleted. */
    public boolean projectActive(UUID projectId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM gata_projects p JOIN gata_customers c ON c.id = p.customer_id
                                       WHERE p.id = :id AND p.deleted_at IS NULL AND c.deleted_at IS NULL)
                        """)
                .param("id", projectId)
                .query(Boolean.class)
                .single();
    }

    /** Those of the given documents that are not documents of the project, in the order given. */
    public List<UUID> notInProject(UUID projectId, List<UUID> documentIds) {
        if (documentIds.isEmpty()) {
            return List.of();
        }
        List<UUID> found = jdbc.sql("""
                        SELECT id FROM gata_documents
                        WHERE project_id = :projectId AND id = ANY (CAST(:ids AS uuid[]))
                        """)
                .param("projectId", projectId)
                .param("ids", arrayLiteral(documentIds.stream().map(UUID::toString).toList()))
                .query(UUID.class)
                .list();
        List<UUID> missing = new ArrayList<>(documentIds);
        missing.removeAll(found);
        return List.copyOf(missing);
    }

    /**
     * A Postgres array literal; every element double-quoted, with backslash and quote escaped. The
     * same form as {@code ChunkSearchRepository.arrayLiteral}, which is package-private to search:
     * a literal bound as text and cast in SQL avoids driver-specific array binding, and an empty
     * list is {@code {}}, which {@code cardinality} reads as 0 where a bound null would need a type.
     */
    static String arrayLiteral(Collection<String> values) {
        StringBuilder b = new StringBuilder("{");
        for (String v : values) {
            if (b.length() > 1) {
                b.append(',');
            }
            b.append('"').append(v.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return b.append('}').toString();
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
