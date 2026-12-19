package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.ModelService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * gata_service_status: which services are paused, and their probes. A row means paused; every
 * instance reads the same rows, so a service one instance found down is paused for all of them.
 */
@Repository
public class ServiceStatusRepository {

    /**
     * A paused service.
     *
     * @param probeFailures probes that failed since the pause
     */
    public record PausedService(ModelService service, Instant pausedAt, String lastError, Instant nextProbeAt,
                                int probeFailures) {
    }

    /**
     * What recording a pause did.
     *
     * @param nextProbeAt when the service is probed next; the run that found it down waits until then
     * @param started     true when this call paused the service, false when it was paused already
     */
    public record Pause(Instant nextProbeAt, boolean started) {
    }

    private final JdbcClient jdbc;

    public ServiceStatusRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Pauses {@code service}, or keeps it paused with {@code error} as its latest error. A service
     * paused already keeps its pause time and its next probe: a second run finding it down changes
     * neither how long it has been out nor when it is probed.
     */
    public Pause pause(ModelService service, String error, Duration firstProbe) {
        return jdbc.sql("""
                        INSERT INTO gata_service_status (service, paused_at, last_error, next_probe_at)
                        VALUES (:service, now(), :error, now() + make_interval(secs => :probeSeconds))
                        ON CONFLICT (service) DO UPDATE SET last_error = EXCLUDED.last_error
                        RETURNING next_probe_at, (xmax = 0) AS started
                        """)
                .param("service", service.name())
                .param("error", error)
                .param("probeSeconds", firstProbe.toSeconds())
                .query((rs, n) -> new Pause(rs.getTimestamp("next_probe_at").toInstant(), rs.getBoolean("started")))
                .single();
    }

    /** Services paused now. */
    public Set<ModelService> paused() {
        List<String> names = jdbc.sql("SELECT service FROM gata_service_status").query(String.class).list();
        Set<ModelService> out = EnumSet.noneOf(ModelService.class);
        names.forEach(n -> out.add(ModelService.valueOf(n)));
        return out;
    }

    public List<PausedService> all() {
        return jdbc.sql("""
                        SELECT service, paused_at, last_error, next_probe_at, probe_failures
                        FROM gata_service_status
                        ORDER BY service
                        """)
                .query(ServiceStatusRepository::row)
                .list();
    }

    /**
     * The paused services whose probe is due, with their next probe moved {@code hold} ahead first,
     * in one statement: the instance that gets a row probes it, and the others skip it.
     */
    public List<PausedService> claimDue(Duration hold) {
        return jdbc.sql("""
                        UPDATE gata_service_status
                        SET next_probe_at = now() + make_interval(secs => :holdSeconds)
                        WHERE next_probe_at <= now()
                        RETURNING service, paused_at, last_error, next_probe_at, probe_failures
                        """)
                .param("holdSeconds", hold.toSeconds())
                .query(ServiceStatusRepository::row)
                .list();
    }

    /** Records a failed probe and when to probe again. */
    public void probeFailed(ModelService service, String error, Duration wait) {
        jdbc.sql("""
                        UPDATE gata_service_status
                        SET probe_failures = probe_failures + 1, last_error = :error,
                            next_probe_at = now() + make_interval(secs => :waitSeconds)
                        WHERE service = :service
                        """)
                .param("service", service.name())
                .param("error", error)
                .param("waitSeconds", wait.toSeconds())
                .update();
    }

    /**
     * Resumes {@code service}: deletes its row and makes the runs waiting at its steps claimable
     * now, instead of at the probe time they were given when they paused.
     *
     * @return how long the service was paused; empty when it was not paused (another instance resumed it)
     */
    @Transactional
    public Optional<Duration> resume(ModelService service) {
        Optional<Duration> down = jdbc.sql("""
                        DELETE FROM gata_service_status
                        WHERE service = :service
                        RETURNING extract(epoch FROM now() - paused_at)
                        """)
                .param("service", service.name())
                .query(Double.class)
                .optional()
                .map(seconds -> Duration.ofMillis(Math.round(seconds * 1000)));
        if (down.isPresent()) {
            jdbc.sql("""
                            UPDATE gata_ingestion_runs
                            SET next_attempt_at = now()
                            WHERE step_status = 'PENDING' AND next_attempt_at > now()
                              AND current_step = ANY (CAST(:steps AS integer[]))
                            """)
                    .param("steps", RunRepository.array(service.steps()))
                    .update();
        }
        return down;
    }

    private static PausedService row(ResultSet rs, int n) throws SQLException {
        return new PausedService(ModelService.valueOf(rs.getString("service")), rs.getTimestamp("paused_at").toInstant(),
                rs.getString("last_error"), rs.getTimestamp("next_probe_at").toInstant(), rs.getInt("probe_failures"));
    }
}
