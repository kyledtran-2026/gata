package net.peaxy.gata.intake.embedding.instruction;

import net.peaxy.gata.intake.embedding.QuerySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * gata_project_query_instructions: one current instruction per project, earlier ones kept as
 * retired rows, so a query hash logged by GATA-CHAT can always be traced to its instruction text.
 */
@Repository
public class ProjectQueryInstructionRepository {

    public record InstructionRow(UUID id, UUID projectId, String instruction, String sha256, Instant created,
                                 @Nullable Instant retiredAt) {
    }

    private static final RowMapper<InstructionRow> ROW = (rs, n) -> {
        OffsetDateTime retired = rs.getObject("retired_at", OffsetDateTime.class);
        return new InstructionRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getString("instruction"), rs.getString("sha256"),
                rs.getObject("created", OffsetDateTime.class).toInstant(), retired == null ? null : retired.toInstant());
    };

    private final JdbcClient jdbc;

    public ProjectQueryInstructionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean projectActive(UUID projectId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM gata_projects WHERE id = :id AND deleted_at IS NULL)")
                .param("id", projectId)
                .query(Boolean.class)
                .single();
    }

    public Optional<InstructionRow> current(UUID projectId) {
        return jdbc.sql("""
                        SELECT id, project_id, instruction, sha256, created, retired_at
                        FROM gata_project_query_instructions
                        WHERE project_id = :projectId AND retired_at IS NULL
                        """)
                .param("projectId", projectId)
                .query(ROW)
                .optional();
    }

    /** Newest first, the current one included. */
    public List<InstructionRow> history(UUID projectId) {
        return jdbc.sql("""
                        SELECT id, project_id, instruction, sha256, created, retired_at
                        FROM gata_project_query_instructions
                        WHERE project_id = :projectId
                        ORDER BY created DESC
                        """)
                .param("projectId", projectId)
                .query(ROW)
                .list();
    }

    /**
     * Makes {@code instruction} current. Setting the current text again changes nothing, so a
     * repeated PUT does not add history. The project row is locked, so two concurrent PUTs for a
     * project run one after the other instead of failing on the one-current-row index.
     */
    @Transactional
    public InstructionRow replace(UUID projectId, String instruction) {
        String text = instruction.strip();
        jdbc.sql("SELECT id FROM gata_projects WHERE id = :id FOR UPDATE").param("id", projectId).query(UUID.class).list();
        Optional<InstructionRow> current = current(projectId);
        if (current.isPresent() && current.get().instruction().equals(text)) {
            return current.get();
        }
        retireCurrent(projectId);
        return jdbc.sql("""
                        INSERT INTO gata_project_query_instructions (project_id, instruction, sha256)
                        VALUES (:projectId, :instruction, :sha256)
                        RETURNING id, project_id, instruction, sha256, created, retired_at
                        """)
                .param("projectId", projectId)
                .param("instruction", text)
                .param("sha256", QuerySpec.instructionSha256(text))
                .query(ROW)
                .single();
    }

    /** Retires the current instruction, so the project uses the default one. */
    @Transactional
    public boolean retireCurrent(UUID projectId) {
        return jdbc.sql("""
                        UPDATE gata_project_query_instructions
                        SET retired_at = now()
                        WHERE project_id = :projectId AND retired_at IS NULL
                        """)
                .param("projectId", projectId)
                .update() > 0;
    }
}
