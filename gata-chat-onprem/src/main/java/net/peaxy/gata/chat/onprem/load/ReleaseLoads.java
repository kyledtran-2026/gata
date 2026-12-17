package net.peaxy.gata.chat.onprem.load;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.load.EvaluationResult;
import net.peaxy.gata.chat.core.load.LoadFailure;
import net.peaxy.gata.chat.core.load.LoadPipeline;
import net.peaxy.gata.chat.core.load.LoadStep;
import net.peaxy.gata.core.release.ReleaseJson;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.util.UuidV7;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** The log of loads, in {@code catalog.release_loads}. Each change is committed at once, so progress is visible. */
@Repository
public class ReleaseLoads {

    private static final String SELECT = """
            SELECT id, file_name, project_id, release_id, release_name, status, step, failure, message, key_id,
                   evaluation::text AS evaluation, started, finished
            FROM catalog.release_loads
            """;

    private static final RowMapper<ReleaseLoad> LOAD = (rs, n) -> {
        String evaluation = rs.getString("evaluation");
        OffsetDateTime finished = rs.getObject("finished", OffsetDateTime.class);
        return new ReleaseLoad(rs.getObject("id", UUID.class), rs.getString("file_name"),
                rs.getObject("project_id", UUID.class), rs.getObject("release_id", UUID.class),
                rs.getString("release_name"), ReleaseLoad.Status.valueOf(rs.getString("status")),
                constant(LoadStep.class, rs, "step"), constant(LoadFailure.class, rs, "failure"), rs.getString("message"),
                rs.getString("key_id"),
                evaluation == null ? null
                        : ReleaseJson.read("catalog.release_loads.evaluation", evaluation, EvaluationResult.class),
                rs.getObject("started", OffsetDateTime.class).toInstant(),
                finished == null ? null : finished.toInstant());
    };

    private static <E extends Enum<E>> @Nullable E constant(Class<E> type, ResultSet rs, String column) throws SQLException {
        String name = rs.getString(column);
        return name == null ? null : Enum.valueOf(type, name);
    }

    private final JdbcClient jdbc;

    public ReleaseLoads(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Newest first. */
    public List<ReleaseLoad> newest(int limit) {
        return jdbc.sql(SELECT + "ORDER BY started DESC, id DESC LIMIT :limit").param("limit", limit).query(LOAD).list();
    }

    /** @throws ChatException.NotFound there is no such load */
    public ReleaseLoad get(UUID id) {
        return jdbc.sql(SELECT + "WHERE id = :id").param("id", id).query(LOAD).optional()
                .orElseThrow(() -> new ChatException.NotFound("There is no load " + id));
    }

    /** Whether this package has ever become active here. */
    boolean succeeded(String packageSha256) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM catalog.release_loads
                                       WHERE package_sha256 = :sha256 AND status = 'SUCCEEDED')
                        """)
                .param("sha256", packageSha256).query(Boolean.class).single();
    }

    UUID queued(String fileName, String packageSha256, ReleaseManifest manifest) {
        UUID id = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO catalog.release_loads (id, file_name, package_sha256, project_id, release_id, release_name, status)
                        VALUES (:id, :file, :sha256, :project, :release, :name, 'QUEUED')
                        """)
                .param("id", id).param("file", fileName).param("sha256", packageSha256)
                .param("project", manifest.project().id()).param("release", manifest.releaseId())
                .param("name", manifest.name().toString()).update();
        return id;
    }

    void step(UUID id, LoadStep step) {
        jdbc.sql("UPDATE catalog.release_loads SET status = 'RUNNING', step = :step WHERE id = :id")
                .param("step", step.name()).param("id", id).update();
    }

    void succeeded(UUID id, LoadPipeline.Report report) {
        EvaluationResult evaluation = report.evaluation();
        jdbc.sql("""
                        UPDATE catalog.release_loads SET status = 'SUCCEEDED', key_id = :key,
                               evaluation = CAST(:evaluation AS jsonb), finished = clock_timestamp()
                        WHERE id = :id
                        """)
                .param("key", report.keyId())
                .param("evaluation", evaluation == null ? null : ReleaseJson.mapper().writeValueAsString(evaluation))
                .param("id", id).update();
    }

    void failed(UUID id, LoadFailure failure, String message) {
        jdbc.sql("""
                        UPDATE catalog.release_loads SET status = 'FAILED', failure = :failure, message = :message,
                               finished = clock_timestamp()
                        WHERE id = :id
                        """)
                .param("failure", failure.name()).param("message", message).param("id", id).update();
    }

    /** A load that had not ended when the application stopped. */
    record Unfinished(UUID releaseId, Instant started) {
    }

    /** Closes the loads that had not ended when the application stopped. */
    List<Unfinished> interruptUnfinished() {
        return jdbc.sql("""
                UPDATE catalog.release_loads SET status = 'INTERRUPTED', finished = clock_timestamp()
                WHERE status IN ('QUEUED', 'RUNNING') RETURNING release_id, started
                """).query((rs, n) -> new Unfinished(rs.getObject("release_id", UUID.class),
                rs.getObject("started", OffsetDateTime.class).toInstant())).list();
    }
}
