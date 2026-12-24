package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.learning.LearningSessionRepository;
import net.peaxy.gata.intake.source.SourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No work is claimed for a disabled or deleted project, and it goes on where it stopped once enabled:
 * runs, lane slots, source syncs, and learning analyses, against the real schema and views.
 *
 * <p>Every test runs in a transaction that is rolled back. The rows are dated 2000, so they come
 * before any other work in the database, and the lane is one only this test uses.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class DisabledProjectWorkTest {

    private static final String WORKER = "disabled-project-test";
    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final Lane LANE = new Lane("disabled-test", Set.of(Step.DESCRIBE_IMAGES, Step.CHUNK), 1);

    @Autowired
    JdbcClient jdbc;
    @Autowired
    ServiceStatusRepository services;
    @Autowired
    SourceRepository sources;
    @Autowired
    LearningSessionRepository learning;

    private RunRepository runs;
    private RunQueue queue;
    private UUID customer;
    private UUID manuals;
    private UUID drawings;
    private UUID manualsRun;
    private UUID drawingsRun;

    @BeforeEach
    void createRows() {
        Lanes lanes = new Lanes(List.of(LANE));
        runs = new RunRepository(jdbc, lanes);
        queue = new RunQueue(jdbc, lanes, services);
        String tag = UUID.randomUUID().toString().substring(0, 8);
        customer = jdbc.sql("INSERT INTO gata_customers (name, object_name) VALUES (:n, :o) RETURNING id")
                .param("n", "disabled work test " + tag).param("o", "disabled-work-test-" + tag)
                .query(UUID.class).single();
        manuals = project("manuals");
        drawings = project("drawings");
        manualsRun = run(manuals, 1);
        drawingsRun = run(drawings, 2);
    }

    @Test
    void theRunningStepFinishesAndTheRunGoesOnFromThereOnceEnabled() {
        assertEquals(List.of(manualsRun), admitted());
        disable("projects", manuals);

        assertEquals("RUNNING", state(manualsRun));
        assertEquals(List.of(), admitted(), "the running step keeps the only slot");
        assertTrue(runs.markDone(manualsRun, WORKER), "its result is recorded");
        assertEquals("DISABLED", state(manualsRun));

        assertEquals(List.of(drawingsRun), admitted(), "another project's run takes the slot");
        assertFalse(claimed().contains(manualsRun));
        assertEquals(0, waiting(manuals), "a disabled project's run is in no queue");

        enable("projects", manuals);
        assertEquals("QUEUED", state(manualsRun));
        assertEquals(1, waiting(manuals));
        assertTrue(runs.markFailed(drawingsRun, WORKER, "ends its stay in the lane"));
        List<ClaimedRun> next = runs.admit(LANE, 1, WORKER, LEASE, List.of());
        assertEquals(manualsRun, next.getFirst().runId());
        assertEquals(Step.CHUNK, next.getFirst().step(), "the step after the one that finished");
    }

    @Test
    void aDisabledOrDeletedCustomerStopsEveryProject() {
        disable("customers", customer);
        assertEquals(List.of(), ours(admitted()));
        assertEquals("DISABLED", state(drawingsRun));

        enable("customers", customer);
        jdbc.sql("UPDATE gata_projects SET deleted_at = now() WHERE id = :p").param("p", manuals).update();
        assertEquals(List.of(drawingsRun), admitted(), "a deleted project's run is passed over");
        assertEquals(Optional.empty(), stateIfListed(manualsRun));
    }

    @Test
    void aRunWhoseWorkerDiedIsNotTakenOverWhileDisabledAndGivesUpItsSlot() {
        assertEquals(List.of(manualsRun), admitted());
        jdbc.sql("UPDATE gata_ingestion_runs SET lease_expires_at = now() - interval '1 minute' WHERE id = :r")
                .param("r", manualsRun).update();
        disable("projects", manuals);

        assertEquals("DISABLED", state(manualsRun));
        assertEquals(List.of(drawingsRun), admitted());
        assertFalse(claimed().contains(manualsRun));
    }

    @Test
    void anOverdueSyncWaitsForEnabling() {
        UUID source = jdbc.sql("""
                        INSERT INTO gata_sources (project_id, type, name, sync_interval, next_sync_at)
                        VALUES (:p, 'OBJECT_STORE', 'Bucket', interval '1 day', timestamptz '2000-01-01')
                        RETURNING id
                        """)
                .param("p", manuals).query(UUID.class).single();
        disable("projects", manuals);
        assertFalse(sources.claimDue(1, WORKER, LEASE).contains(source));
        assertFalse(sources.claim(source, WORKER, LEASE));

        enable("projects", manuals);
        assertEquals(List.of(source), sources.claimDue(1, WORKER, LEASE));
    }

    @Test
    void aLearningAnalysisWaitsForEnabling() {
        UUID session = jdbc.sql("""
                        INSERT INTO gata_learning_sessions (project_id, status, updated, method, analysis_no)
                        VALUES (:p, 'ANALYZING', timestamptz '2000-01-01', 'DETERMINISTIC', 1)
                        RETURNING id
                        """)
                .param("p", manuals).query(UUID.class).single();
        disable("projects", manuals);
        assertFalse(learning.claim(WORKER, LEASE).filter(c -> c.sessionId().equals(session)).isPresent());

        enable("projects", manuals);
        assertEquals(Optional.of(session), learning.claim(WORKER, LEASE).map(LearningSessionRepository.Claim::sessionId));
    }

    // ---------------------------------------------------------------- helpers

    private List<UUID> admitted() {
        return runs.admit(LANE, 1, WORKER, LEASE, List.of()).stream().map(ClaimedRun::runId).toList();
    }

    private List<UUID> claimed() {
        return runs.claim(10, WORKER, LEASE, List.of()).stream().map(ClaimedRun::runId).toList();
    }

    /** Runs of other projects of a shared database may be admitted when this test's are not. */
    private List<UUID> ours(List<UUID> ids) {
        return ids.stream().filter(List.of(manualsRun, drawingsRun)::contains).toList();
    }

    private int waiting(UUID project) {
        return queue.project(project).getFirst().waiting();
    }

    private String state(UUID run) {
        return stateIfListed(run).orElseThrow();
    }

    private Optional<String> stateIfListed(UUID run) {
        return jdbc.sql("SELECT state FROM gata_run_status WHERE run_id = :r").param("r", run)
                .query(String.class).optional();
    }

    /** {@code table} is one of this class's own literals. */
    private void disable(String table, UUID id) {
        jdbc.sql("UPDATE gata_" + table + " SET disabled_at = now(), disabled_by = 'test' WHERE id = :id")
                .param("id", id).update();
    }

    private void enable(String table, UUID id) {
        jdbc.sql("UPDATE gata_" + table + " SET disabled_at = NULL, disabled_by = NULL WHERE id = :id")
                .param("id", id).update();
    }

    private UUID project(String name) {
        return jdbc.sql("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, :n, :n) RETURNING id")
                .param("c", customer).param("n", name).query(UUID.class).single();
    }

    /** An uploaded document whose run waits for the lane; {@code day} orders the runs. */
    private UUID run(UUID project, int day) {
        UUID source = jdbc.sql("INSERT INTO gata_sources (project_id, type, name) VALUES (:p, 'UPLOAD', 'Uploads') RETURNING id")
                .param("p", project).query(UUID.class).single();
        UUID document = jdbc.sql("""
                        INSERT INTO gata_documents (project_id, source_id, external_id, original_filename, file_ext,
                                                    object_name)
                        SELECT :p, :s, 'tm-1', 'TM-1', t.id, 'tm-1'
                        FROM gata_doctypes t ORDER BY t.id LIMIT 1
                        RETURNING id
                        """)
                .param("p", project).param("s", source).query(UUID.class).single();
        UUID version = jdbc.sql("""
                        INSERT INTO gata_document_versions (document_id, version_no, sha256, size_bytes, source_key)
                        VALUES (:d, 1, repeat('a', 64), 1, 'disabled-work-test/source')
                        RETURNING id
                        """)
                .param("d", document).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO gata_ingestion_runs (version_id, run_no, steps, current_step, step_status,
                                                         object_prefix, created, next_attempt_at)
                        VALUES (:v, 1, ARRAY[gata_first_step(), CAST(:images AS integer), CAST(:chunk AS integer),
                                             gata_last_step()],
                                gata_first_step(), 'DONE', 'disabled-work-test/',
                                timestamptz '2000-01-01' + make_interval(days => :day),
                                timestamptz '2000-01-01' + make_interval(days => :day))
                        RETURNING id
                        """)
                .param("v", version).param("images", Step.DESCRIBE_IMAGES.id()).param("chunk", Step.CHUNK.id())
                .param("day", day).query(UUID.class).single();
    }
}
