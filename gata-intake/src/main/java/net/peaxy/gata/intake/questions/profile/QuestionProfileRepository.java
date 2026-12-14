package net.peaxy.gata.intake.questions.profile;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL for gata_question_profiles and a project's selected profile. JdbcClient, like the extraction
 * profiles, because versions are numbered in SQL under an advisory lock.
 *
 * <p>{@code customerId} null means the built-in scope. It is passed with {@code CAST(... AS uuid)}
 * so Postgres knows the parameter's type when the value is null.
 */
@Repository
public class QuestionProfileRepository {

    /** A stored profile version, without its parsed fields. */
    public record ProfileRow(UUID id, @Nullable UUID customerId, String name, int version, String description,
                             String source, String sha256, boolean builtin, Instant created) {
    }

    /** An active project with its customer and the profile version it selected; null when it selected none. */
    public record ProjectRef(UUID projectId, UUID customerId, @Nullable UUID questionProfileId) {
    }

    private static final String COLUMNS = "id, customer_id, name, version, description, source, sha256, builtin, created";

    private final JdbcClient jdbc;

    public QuestionProfileRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<ProfileRow> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_question_profiles WHERE id = :id")
                .param("id", id)
                .query(ROW)
                .optional();
    }

    /** Newest version of the name in one scope: a customer's, or the built-ins with null. */
    public Optional<ProfileRow> latest(@Nullable UUID customerId, String name) {
        return jdbc.sql("""
                        SELECT %s
                        FROM gata_question_profiles
                        WHERE customer_id IS NOT DISTINCT FROM CAST(:customerId AS uuid) AND name = :name
                        ORDER BY version DESC
                        LIMIT 1
                        """.formatted(COLUMNS))
                .param("customerId", customerId)
                .param("name", name)
                .query(ROW)
                .optional();
    }

    /**
     * Newest version of the name the customer may use. The customer's own profile comes before a
     * built-in of the same name, so a customer that copied "technician" and kept the name gets its
     * copy when it selects by name.
     */
    public Optional<ProfileRow> latestVisible(UUID customerId, String name) {
        return jdbc.sql("""
                        SELECT %s
                        FROM gata_question_profiles
                        WHERE name = :name AND (customer_id IS NULL OR customer_id = :customerId)
                        ORDER BY customer_id NULLS LAST, version DESC
                        LIMIT 1
                        """.formatted(COLUMNS))
                .param("customerId", customerId)
                .param("name", name)
                .query(ROW)
                .optional();
    }

    /** The newest version of every built-in profile and, with a customer, of every profile of that customer. */
    public List<ProfileRow> listLatestVisible(@Nullable UUID customerId) {
        return jdbc.sql("""
                        SELECT DISTINCT ON (customer_id, name) %s
                        FROM gata_question_profiles
                        WHERE customer_id IS NULL OR customer_id = CAST(:customerId AS uuid)
                        ORDER BY customer_id NULLS FIRST, name, version DESC
                        """.formatted(COLUMNS))
                .param("customerId", customerId)
                .query(ROW)
                .list();
    }

    /**
     * Serializes version numbering of one profile name until the transaction ends, so two saves of
     * the same name cannot both take the same next version.
     */
    public void lockName(@Nullable UUID customerId, String name) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "gata_question_profiles:" + customerId + ":" + name)
                .query((rs, n) -> 1)
                .single();
    }

    /** Inserts the next version of the name; call {@link #lockName} first in the same transaction. */
    public ProfileRow insertNextVersion(@Nullable UUID customerId, String name, String description, String source,
                                       String definitionJson, String sha256, boolean builtin) {
        return jdbc.sql("""
                        INSERT INTO gata_question_profiles (customer_id, name, version, description, source, definition,
                                                            sha256, builtin)
                        SELECT CAST(:customerId AS uuid), :name, coalesce(max(version), 0) + 1, :description, :source,
                               CAST(:definition AS jsonb), :sha256, :builtin
                        FROM gata_question_profiles
                        WHERE customer_id IS NOT DISTINCT FROM CAST(:customerId AS uuid) AND name = :name
                        RETURNING %s
                        """.formatted(COLUMNS))
                .param("customerId", customerId)
                .param("name", name)
                .param("description", description)
                .param("source", source)
                .param("definition", definitionJson)
                .param("sha256", sha256)
                .param("builtin", builtin)
                .query(ROW)
                .single();
    }

    public boolean customerActive(UUID customerId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM gata_customers WHERE id = :id AND deleted_at IS NULL)")
                .param("id", customerId)
                .query(Boolean.class)
                .single();
    }

    /** The project, if it and its customer are not soft deleted, with its selected profile. */
    public Optional<ProjectRef> project(UUID projectId) {
        return jdbc.sql("""
                        SELECT p.id, p.customer_id, s.question_profile_id
                        FROM gata_projects p
                        JOIN gata_customers c ON c.id = p.customer_id
                        LEFT JOIN gata_project_ingestion_settings s ON s.project_id = p.id
                        WHERE p.id = :projectId AND p.deleted_at IS NULL AND c.deleted_at IS NULL
                        """)
                .param("projectId", projectId)
                .query((rs, n) -> new ProjectRef(rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class),
                        rs.getObject("question_profile_id", UUID.class)))
                .optional();
    }

    /**
     * Sets or, with null, removes the project's profile. The settings row may not exist yet; it is
     * created with no hold, which is what a project without a row already has.
     */
    public void setProjectProfile(UUID projectId, @Nullable UUID profileId) {
        jdbc.sql("""
                        INSERT INTO gata_project_ingestion_settings (project_id, question_profile_id)
                        VALUES (:projectId, :profileId)
                        ON CONFLICT (project_id) DO UPDATE SET question_profile_id = EXCLUDED.question_profile_id
                        """)
                .param("projectId", projectId)
                .param("profileId", profileId)
                .update();
    }

    private static final RowMapper<ProfileRow> ROW = (rs, n) -> new ProfileRow(
            rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class), rs.getString("name"),
            rs.getInt("version"), rs.getString("description") == null ? "" : rs.getString("description"),
            rs.getString("source"), rs.getString("sha256"), rs.getBoolean("builtin"),
            instant(rs.getTimestamp("created")));

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
