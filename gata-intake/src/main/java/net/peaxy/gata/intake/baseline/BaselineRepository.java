package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.core.embedding.Vectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * gata_baseline_chunks, gata_baseline_embeddings and gata_baseline_builds through JdbcClient. Rows
 * travel as JSON parameters and vectors in pgvector's text form, as for gata_chunks.
 */
@Repository
public class BaselineRepository {

    private static final TypeReference<Map<String, Object>> SETTINGS = new TypeReference<>() {
    };

    /** Vectors per statement: a few megabytes of text at 1,024 dimensions. */
    private static final int VECTOR_ROWS = 256;

    private static final RowMapper<BaselineRun> RUN = (rs, n) -> {
        UUID profile = rs.getObject("profile_id", UUID.class);
        return new BaselineRun(rs.getObject("document_id", UUID.class), rs.getString("original_filename"),
                rs.getObject("run_id", UUID.class), rs.getString("object_prefix"), rs.getString("content_type"),
                instant(rs, "completed_at"), profile == null ? null
                : new BaselineRun.Profile(profile, rs.getString("profile_name"), rs.getInt("profile_version")));
    };

    /**
     * A level of a run to store.
     *
     * @param vectors     new vectors by embed_sha256; a chunk whose hash is not here gets a stored
     *                    baseline vector of the document
     * @param inputTokens tokens sent to the model for {@code vectors}
     */
    public record NewBuild(BaselineRun run, BaselineLevel level, short spaceId, BaselineRecipe recipe,
                           List<BaselineDraft> drafts, Map<String, float[]> vectors, long inputTokens) {
    }

    /**
     * What a build was made from changed before it was stored; nothing was stored. A type of its own,
     * because Spring's exception translation turns an IllegalStateException thrown by a repository
     * into an InvalidDataAccessApiUsageException.
     */
    public static final class BuildOutdated extends RuntimeException {
        BuildOutdated(String message) {
            super(message);
        }
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public BaselineRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The active run of every ACTIVE document of the project: what searches of the live index see. */
    public List<BaselineRun> activeRuns(UUID projectId) {
        return jdbc.sql("""
                        SELECT d.id AS document_id, d.original_filename, r.id AS run_id, r.object_prefix,
                               r.completed_at, v.content_type, p.id AS profile_id, p.name AS profile_name,
                               p.version AS profile_version
                        FROM gata_documents d
                        JOIN gata_ingestion_runs r ON r.id = d.active_run_id
                        JOIN gata_document_versions v ON v.id = r.version_id
                        LEFT JOIN gata_extraction_profiles p ON p.id = r.extraction_profile_id
                        WHERE d.project_id = :projectId AND d.status = 'ACTIVE'
                        ORDER BY lower(d.original_filename), d.id
                        """)
                .param("projectId", projectId)
                .query(RUN)
                .list();
    }

    /** The builds of the project's active runs; {@link #replace} keeps one per run and level. */
    public List<BaselineBuild> builds(UUID projectId) {
        return jdbc.sql("""
                        SELECT b.ingestion_run_id, b.level, b.space_id, b.builder_version, b.settings::text AS settings,
                               b.chunks, b.embedded, b.reused, b.input_tokens, b.built_at
                        FROM gata_baseline_builds b
                        JOIN gata_documents d ON d.active_run_id = b.ingestion_run_id
                        WHERE d.project_id = :projectId
                        """)
                .param("projectId", projectId)
                .query(this::build)
                .list();
    }

    /** Hashes of the texts the document has baseline vectors for in the space, over its runs and levels. */
    public Set<String> embeddedHashes(UUID documentId, short spaceId) {
        return new HashSet<>(jdbc.sql("""
                        SELECT DISTINCT c.embed_sha256
                        FROM gata_baseline_chunks c
                        JOIN gata_baseline_embeddings e ON e.chunk_id = c.id AND e.space_id = :spaceId
                        WHERE c.document_id = :documentId
                        """)
                .param("documentId", documentId)
                .param("spaceId", spaceId)
                .query(String.class)
                .list());
    }

    /**
     * Replaces the run's rows of the level, with their vectors and build row, in one transaction: a
     * search sees the old level or the new one. Vectors to copy may belong to the rows being
     * replaced, so all vectors are gathered in a temporary table before the old rows go.
     *
     * <p>Builds of the level in other spaces go too: their chunks are the ones replaced.
     *
     * @throws BuildOutdated when the run was refreshed or deleted since it was read, or a vector to
     *                       copy is gone; nothing is changed
     */
    @Transactional
    public BaselineBuild replace(NewBuild b) {
        requireUnchanged(b.run());
        gatherVectors(b);
        jdbc.sql("DELETE FROM gata_baseline_builds WHERE ingestion_run_id = :runId AND level = :level")
                .param("runId", b.run().runId())
                .param("level", b.level().code())
                .update();
        jdbc.sql("DELETE FROM gata_baseline_chunks WHERE ingestion_run_id = :runId AND level = :level")
                .param("runId", b.run().runId())
                .param("level", b.level().code())
                .update();
        int chunks = insertChunks(b);
        int vectors = jdbc.sql("""
                        INSERT INTO gata_baseline_embeddings (space_id, chunk_id, embedding)
                        SELECT :spaceId, c.id, v.embedding
                        FROM gata_baseline_chunks c
                        JOIN gata_baseline_vectors v ON v.embed_sha256 = c.embed_sha256
                        WHERE c.ingestion_run_id = :runId AND c.level = :level
                        """)
                .param("spaceId", b.spaceId())
                .param("runId", b.run().runId())
                .param("level", b.level().code())
                .update();
        if (vectors != chunks) {
            throw new BuildOutdated((chunks - vectors) + " of " + chunks + " chunks have no vector: stored"
                    + " vectors of the document were deleted during the build; build again");
        }
        return jdbc.sql("""
                        INSERT INTO gata_baseline_builds AS b (ingestion_run_id, level, space_id, builder_version,
                            settings, chunks, embedded, reused, input_tokens)
                        VALUES (:runId, :level, :spaceId, :builderVersion, CAST(:settings AS jsonb), :chunks, :embedded,
                            :reused, :inputTokens)
                        RETURNING b.ingestion_run_id, b.level, b.space_id, b.builder_version,
                            b.settings::text AS settings, b.chunks, b.embedded, b.reused, b.input_tokens, b.built_at
                        """)
                .param("runId", b.run().runId())
                .param("level", b.level().code())
                .param("spaceId", b.spaceId())
                .param("builderVersion", b.recipe().builderVersion())
                .param("settings", json.writeValueAsString(b.recipe().settings()))
                .param("chunks", chunks)
                .param("embedded", b.vectors().size())
                .param("reused", chunks - b.vectors().size())
                .param("inputTokens", b.inputTokens())
                .query(this::build)
                .single();
    }

    /** Removes the levels of every run of the project, active or not. */
    @Transactional
    public void delete(UUID projectId, Set<BaselineLevel> levels) {
        List<String> codes = levels.stream().map(BaselineLevel::code).toList();
        jdbc.sql("""
                        DELETE FROM gata_baseline_builds b
                        USING gata_ingestion_runs r, gata_document_versions v, gata_documents d
                        WHERE r.id = b.ingestion_run_id AND v.id = r.version_id AND d.id = v.document_id
                          AND d.project_id = :projectId AND b.level IN (:levels)
                        """)
                .param("projectId", projectId)
                .param("levels", codes)
                .update();
        jdbc.sql("DELETE FROM gata_baseline_chunks WHERE project_id = :projectId AND level IN (:levels)")
                .param("projectId", projectId)
                .param("levels", codes)
                .update();
    }

    /** Locks the run's row, so a refresh waits for the build's few statements instead of passing it. */
    private void requireUnchanged(BaselineRun run) {
        boolean unchanged = jdbc.sql("""
                        SELECT completed_at FROM gata_ingestion_runs WHERE id = :runId AND completed_at IS NOT NULL
                        FOR SHARE
                        """)
                .param("runId", run.runId())
                .query((rs, n) -> instant(rs, "completed_at"))
                .optional()
                .filter(t -> t.equals(run.completedAt()))
                .isPresent();
        if (!unchanged) {
            throw new BuildOutdated("The run was refreshed or deleted during the build; build again when it"
                    + " has finished");
        }
    }

    private void gatherVectors(NewBuild b) {
        jdbc.sql("""
                        CREATE TEMPORARY TABLE IF NOT EXISTS gata_baseline_vectors (
                            embed_sha256 CHAR(64) PRIMARY KEY,
                            embedding    vector NOT NULL
                        ) ON COMMIT DROP
                        """).update();
        jdbc.sql("DELETE FROM gata_baseline_vectors").update();
        List<Map.Entry<String, float[]>> made = new ArrayList<>(b.vectors().entrySet());
        for (int from = 0; from < made.size(); from += VECTOR_ROWS) {
            List<Map<String, Object>> rows = made.subList(from, Math.min(from + VECTOR_ROWS, made.size())).stream()
                    .map(e -> Map.<String, Object>of("sha", e.getKey(), "embedding", Vectors.literal(e.getValue())))
                    .toList();
            jdbc.sql("""
                            INSERT INTO gata_baseline_vectors (embed_sha256, embedding)
                            SELECT r.sha, CAST(r.embedding AS vector)
                            FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(sha text, embedding text)
                            """)
                    .param("rows", json.writeValueAsString(rows))
                    .update();
        }
        List<String> copied = b.drafts().stream().map(BaselineDraft::embedSha256).distinct()
                .filter(sha -> !b.vectors().containsKey(sha)).toList();
        if (copied.isEmpty()) {
            return;
        }
        jdbc.sql("""
                        INSERT INTO gata_baseline_vectors (embed_sha256, embedding)
                        SELECT DISTINCT ON (c.embed_sha256) c.embed_sha256, e.embedding
                        FROM jsonb_array_elements_text(CAST(:hashes AS jsonb)) AS h(sha)
                        JOIN gata_baseline_chunks c
                          ON c.document_id = :documentId AND c.embed_sha256 = CAST(h.sha AS char(64))
                        JOIN gata_baseline_embeddings e ON e.chunk_id = c.id AND e.space_id = :spaceId
                        ORDER BY c.embed_sha256, e.created DESC
                        """)
                .param("hashes", json.writeValueAsString(copied))
                .param("documentId", b.run().documentId())
                .param("spaceId", b.spaceId())
                .update();
    }

    private int insertChunks(NewBuild b) {
        if (b.drafts().isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                        INSERT INTO gata_baseline_chunks (ingestion_run_id, level, ordinal, section_path, header, text,
                            token_count, first_page_idx, last_page_idx, page_labels, element_indexes, embed_sha256)
                        SELECT :runId, :level, r.ordinal, r.section_path, r.header, r.text, r.token_count,
                               r.first_page_idx, r.last_page_idx,
                               ARRAY(SELECT e FROM jsonb_array_elements_text(r.page_labels) WITH ORDINALITY AS a(e, n)
                                     ORDER BY n),
                               ARRAY(SELECT e::integer FROM jsonb_array_elements_text(r.element_indexes)
                                     WITH ORDINALITY AS a(e, n) ORDER BY n),
                               r.embed_sha256
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(ordinal integer, section_path text,
                            header text, text text, token_count integer, first_page_idx integer, last_page_idx integer,
                            page_labels jsonb, element_indexes jsonb, embed_sha256 text)
                        """)
                .param("runId", b.run().runId())
                .param("level", b.level().code())
                .param("rows", json.writeValueAsString(b.drafts().stream().map(BaselineRepository::row).toList()))
                .update();
    }

    private static Map<String, Object> row(BaselineDraft d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ordinal", d.ordinal());
        m.put("section_path", d.sectionPath());
        m.put("header", d.header());
        m.put("text", d.text());
        m.put("token_count", d.tokenCount());
        m.put("first_page_idx", d.firstPageIdx());
        m.put("last_page_idx", d.lastPageIdx());
        m.put("page_labels", d.pageLabels());
        m.put("element_indexes", d.elementIndexes());
        m.put("embed_sha256", d.embedSha256());
        return m;
    }

    private BaselineBuild build(ResultSet rs, int n) throws SQLException {
        return new BaselineBuild(rs.getObject("ingestion_run_id", UUID.class),
                BaselineLevel.valueOf(rs.getString("level")), rs.getShort("space_id"),
                new BaselineRecipe(rs.getString("builder_version"), json.readValue(rs.getString("settings"), SETTINGS)),
                rs.getInt("chunks"), rs.getInt("embedded"), rs.getInt("reused"), rs.getLong("input_tokens"),
                rs.getObject("built_at", OffsetDateTime.class).toInstant());
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
