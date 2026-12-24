package net.peaxy.gata.intake.ingestion.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What runs wait for: a slot in a {@link Lane}, or a paused service. Read-only; the worker's
 * {@link RunRepository} decides, this only reports, with the same rules.
 *
 * <p>A run waits for a lane when it has no slot and the step a claim would run
 * ({@code gata_claim_step}) is a lane step: exactly the runs {@link RunRepository#admit} chooses
 * from. Their order is the admission order, {@code created, id}, so position 1 is the next run to
 * enter. A run held at its hold point, FAILED, or completed waits for nothing, and so does a run of
 * a disabled project: it is not in any queue until the project is enabled.
 */
@Repository
public class RunQueue {

    /**
     * The runs waiting for a lane, with their document ({@code d}) and the step each would run
     * ({@code s.step}); {@code :laneSteps} is the lane's steps. The callers add their columns before
     * it and their conditions after it.
     */
    private static final String WAITING = """
            FROM gata_ingestion_runs r
            JOIN gata_document_versions v ON v.id = r.version_id
            JOIN gata_documents d ON d.id = v.document_id
            CROSS JOIN LATERAL (SELECT gata_claim_step(r.steps, r.current_step, r.step_status, r.next_attempt_at,
                                                       r.lease_expires_at, r.hold_after_step) AS step) s
            WHERE r.lane IS NULL
              AND r.step_status <> 'FAILED'
              AND s.step = ANY (CAST(:laneSteps AS integer[]))
              AND\s""" + RunRepository.OF_LIVE_PROJECT;

    /**
     * A lane as one project sees it: only its own runs are counted.
     *
     * @param inLane  the project's runs holding a slot
     * @param waiting the project's runs waiting to enter
     */
    public record ProjectLane(String lane, int capacity, int inLane, int waiting) {
    }

    /** A run in a lane or waiting for one, for the platform view; {@code step} is written as its id. */
    public record LaneRun(UUID runId, UUID projectId, String document, Step step, String stepStatus,
                          @Nullable Instant enteredAt, @Nullable Integer position) {

        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    /**
     * A lane with every run in it and the first runs waiting.
     *
     * @param steps   the lane's steps in pipeline order, written as their ids
     * @param waiting the number of runs waiting
     * @param next    the first of them, in admission order
     */
    public record LaneView(String lane, Set<Step> steps, int capacity, List<LaneRun> inLane, int waiting,
                           List<LaneRun> next) {
    }

    private final JdbcClient jdbc;
    private final Lanes lanes;
    private final ServiceStatusRepository services;

    public RunQueue(JdbcClient jdbc, Lanes lanes, ServiceStatusRepository services) {
        this.jdbc = jdbc;
        this.lanes = lanes;
        this.services = services;
    }

    /**
     * {@code status} with what the run waits for: its lane (the one it is in, or the one it waits to
     * enter, with its place in the queue) and the paused service its next step needs.
     */
    public RunStatus annotate(RunStatus status) {
        Optional<Upcoming> found = jdbc.sql("""
                        SELECT r.lane, gata_claim_step(r.steps, r.current_step, r.step_status, r.next_attempt_at,
                                                       r.lease_expires_at, r.hold_after_step) AS claim_step,
                               r.step_status, r.current_step,
                               """ + RunRepository.OF_LIVE_PROJECT + """
                         AS live
                        FROM gata_ingestion_runs r
                        WHERE r.id = :runId
                        """)
                .param("runId", status.runId())
                .query((rs, n) -> new Upcoming(rs.getString("lane"), nullableStep(rs, "claim_step"),
                        rs.getString("step_status"), Step.of(rs.getInt("current_step")),
                        rs.getBoolean("live")))
                .optional();
        if (found.isEmpty() || !found.get().live()) {
            return status;
        }
        Upcoming u = found.get();
        // A run given back by a pause is PENDING until the next probe, so no claim step yet; it waits
        // at its own step.
        @Nullable Step next = u.claimStep() != null ? u.claimStep()
                : "PENDING".equals(u.stepStatus()) ? u.currentStep() : null;
        ModelService waitingFor = next == null ? null
                : Optional.ofNullable(next.service()).filter(services.paused()::contains).orElse(null);
        if (u.lane() != null) {
            return status.withWaits(u.lane(), null, waitingFor);
        }
        Optional<Lane> lane = u.claimStep() == null ? Optional.empty() : lanes.laneOf(u.claimStep());
        if (lane.isEmpty()) {
            return status.withWaits(null, null, waitingFor);
        }
        int position = jdbc.sql("SELECT count(*)\n" + WAITING + """

                          AND (r.created, r.id) <= (SELECT created, id FROM gata_ingestion_runs WHERE id = :runId)
                        """)
                .param("laneSteps", RunRepository.array(lane.get().steps()))
                .param("runId", status.runId())
                .query(Integer.class)
                .single();
        return status.withWaits(lane.get().name(), position, waitingFor);
    }

    /** Every lane with the project's runs in it and waiting for it. */
    public List<ProjectLane> project(UUID projectId) {
        List<ProjectLane> out = new ArrayList<>();
        for (Lane lane : lanes.all()) {
            int inLane = jdbc.sql("""
                            SELECT count(*)
                            FROM gata_ingestion_runs r
                            JOIN gata_document_versions v ON v.id = r.version_id
                            JOIN gata_documents d ON d.id = v.document_id
                            WHERE r.lane = :lane AND d.project_id = :projectId
                            """)
                    .param("lane", lane.name())
                    .param("projectId", projectId)
                    .query(Integer.class)
                    .single();
            int waiting = jdbc.sql("SELECT count(*)\n" + WAITING + """

                              AND d.project_id = :projectId
                            """)
                    .param("laneSteps", RunRepository.array(lane.steps()))
                    .param("projectId", projectId)
                    .query(Integer.class)
                    .single();
            out.add(new ProjectLane(lane.name(), lane.capacity(), inLane, waiting));
        }
        return out;
    }

    /** Every lane with its runs and the first {@code limit} runs waiting, across all projects. */
    public List<LaneView> lanes(int limit) {
        List<LaneView> out = new ArrayList<>();
        for (Lane lane : lanes.all()) {
            List<LaneRun> inLane = jdbc.sql("""
                            SELECT r.id, d.project_id, d.original_filename, r.current_step AS step, r.step_status,
                                   r.lane_entered_at, NULL::integer AS position
                            FROM gata_ingestion_runs r
                            JOIN gata_document_versions v ON v.id = r.version_id
                            JOIN gata_documents d ON d.id = v.document_id
                            WHERE r.lane = :lane
                            ORDER BY r.lane_entered_at, r.id
                            """)
                    .param("lane", lane.name())
                    .query(RunQueue::laneRun)
                    .list();
            int waiting = jdbc.sql("SELECT count(*)\n" + WAITING)
                    .param("laneSteps", RunRepository.array(lane.steps()))
                    .query(Integer.class)
                    .single();
            List<LaneRun> next = jdbc.sql("""
                            SELECT r.id, d.project_id, d.original_filename, s.step, r.step_status,
                                   NULL::timestamptz AS lane_entered_at,
                                   row_number() OVER (ORDER BY r.created, r.id) AS position
                            """ + WAITING + """

                            ORDER BY r.created, r.id
                            LIMIT :limit
                            """)
                    .param("laneSteps", RunRepository.array(lane.steps()))
                    .param("limit", limit)
                    .query(RunQueue::laneRun)
                    .list();
            out.add(new LaneView(lane.name(), lane.steps(), lane.capacity(), inLane, waiting, next));
        }
        return out;
    }

    private record Upcoming(@Nullable String lane, @Nullable Step claimStep, String stepStatus, Step currentStep,
                            boolean live) {
    }

    private static LaneRun laneRun(ResultSet rs, int n) throws SQLException {
        OffsetDateTime entered = rs.getObject("lane_entered_at", OffsetDateTime.class);
        return new LaneRun(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getString("original_filename"), Step.of(rs.getInt("step")), rs.getString("step_status"),
                entered == null ? null : entered.toInstant(), nullableInt(rs, "position"));
    }

    private static @Nullable Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static @Nullable Step nullableStep(ResultSet rs, String column) throws SQLException {
        Integer id = nullableInt(rs, column);
        return id == null ? null : Step.of(id);
    }
}
