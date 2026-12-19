package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.mineru.MineruLoad;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.net.URI;
import java.util.Map;
import java.util.stream.Collectors;
import net.peaxy.gata.intake.ingestion.step.Step;

/**
 * {@link MineruLoad} backed by gata_ingestion_runs. A MinerU task is open while its run is still on
 * the parse step (200) with PENDING or RUNNING status and a task id recorded. PENDING is included
 * because a run waiting to retry after a polling error still has its task on that MinerU instance.
 *
 * <p>Runs past step 200 keep their mineru_task_id for troubleshooting, so the step filter is what
 * excludes finished tasks. FAILED runs are excluded because nothing polls their task any more.
 */
@Repository
public class MineruLoadRepository implements MineruLoad {

    private final JdbcClient jdbc;

    public MineruLoadRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<URI, Long> openTasksByBaseUrl() {
        return jdbc.sql("""
                        SELECT mineru_instance, count(*) AS open_tasks
                        FROM gata_ingestion_runs
                        WHERE current_step = :parseStep
                          AND step_status IN ('PENDING', 'RUNNING')
                          AND mineru_task_id IS NOT NULL
                          AND mineru_instance IS NOT NULL
                        GROUP BY mineru_instance
                        """)
                .param("parseStep", Step.PARSE_MINERU.id())
                .query((rs, n) -> Map.entry(URI.create(rs.getString("mineru_instance")), rs.getLong("open_tasks")))
                .list()
                .stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}