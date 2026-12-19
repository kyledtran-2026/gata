package net.peaxy.gata.intake.ingestion.step;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/**
 * {@link StepProgress} on the attempt's own row in gata_ingestion_step_log, found as the run's
 * RUNNING row for the step; the worker keeps at most one per run.
 *
 * <p>Each finished item is one increment in SQL, so items finishing at the same time on different
 * virtual threads are all counted without locking here. A model call takes seconds, so one small
 * update per item costs nothing worth batching.
 *
 * <p>Progress is information only: an update that finds no RUNNING row (the lease was lost and the
 * attempt closed) changes nothing, and the step's own lease checks stop the work.
 */
@Repository
public class JdbcStepProgress implements StepProgress {

    private final JdbcClient jdbc;

    public JdbcStepProgress(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Tracker start(UUID runId, Step step, int total) {
        jdbc.sql("""
                        UPDATE gata_ingestion_step_log
                        SET progress_total = :total, progress_done = 0, progress_failed = 0,
                            progress_last_item = NULL, progress_updated_at = NULL
                        WHERE run_id = :runId AND step = :step AND status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("step", step.id())
                .param("total", total)
                .update();
        return new Tracker() {
            @Override
            public void done(@Nullable String item) {
                advance(runId, step, false, item);
            }

            @Override
            public void failed(@Nullable String item) {
                advance(runId, step, true, item);
            }
        };
    }

    private void advance(UUID runId, Step step, boolean failed, @Nullable String item) {
        jdbc.sql("""
                        UPDATE gata_ingestion_step_log
                        SET progress_done = progress_done + 1,
                            progress_failed = progress_failed + CASE WHEN CAST(:failed AS boolean) THEN 1 ELSE 0 END,
                            progress_last_item = coalesce(CAST(:item AS text), progress_last_item),
                            progress_updated_at = now()
                        WHERE run_id = :runId AND step = :step AND status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("step", step.id())
                .param("failed", failed)
                .param("item", item)
                .update();
    }
}
