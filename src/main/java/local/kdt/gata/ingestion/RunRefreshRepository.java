package local.kdt.gata.ingestion;

import local.kdt.gata.ingestion.step.Refresh;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The refresh columns of gata_ingestion_runs. */
@Repository
public class RunRefreshRepository {

    /** What a refresh request is checked against. */
    public record RunState(List<Integer> steps, String stepStatus) {
    }

    private final JdbcClient jdbc;

    public RunRefreshRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The run's refresh, or {@link Refresh#NONE} when it was never refreshed or does not exist. */
    public Refresh forRun(UUID runId) {
        return jdbc.sql("SELECT refresh_mode, refresh_requested_at FROM gata_ingestion_runs WHERE id = :runId")
                .param("runId", runId)
                .query((rs, n) -> {
                    String mode = rs.getString("refresh_mode");
                    Timestamp at = rs.getTimestamp("refresh_requested_at");
                    return mode == null || at == null ? Refresh.NONE
                            : new Refresh(Refresh.Mode.valueOf(mode), at.toInstant());
                })
                .optional()
                .orElse(Refresh.NONE);
    }

    public Optional<RunState> state(UUID runId) {
        return jdbc.sql("SELECT steps, step_status FROM gata_ingestion_runs WHERE id = :runId")
                .param("runId", runId)
                .query((rs, n) -> new RunState(List.of((Integer[]) rs.getArray("steps").getArray()),
                        rs.getString("step_status")))
                .optional();
    }

    /**
     * Puts the run back to {@code fromStep} as PENDING with the refresh recorded, so the worker
     * claims it and runs that step and every later one again. Only a run that is not being worked
     * on (DONE, including completed, or FAILED) is changed; the condition is in the statement, so
     * a worker claiming the run at the same moment cannot be overwritten.
     *
     * @return false when the run was not in a state to refresh
     */
    public boolean request(UUID runId, int fromStep, Refresh.Mode mode) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET current_step = :fromStep, step_status = 'PENDING', attempts = 0, next_attempt_at = now(),
                            completed_at = NULL, error = NULL, locked_by = NULL, lease_expires_at = NULL,
                            refresh_mode = :mode, refresh_requested_at = now()
                        WHERE id = :runId
                          AND step_status IN ('DONE', 'FAILED')
                          AND :fromStep = ANY (steps)
                        """)
                .param("runId", runId)
                .param("fromStep", fromStep)
                .param("mode", mode.name())
                .update() == 1;
    }
}
