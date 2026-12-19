package net.peaxy.gata.intake.metrics;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.metrics.Metrics.AttemptTotals;
import net.peaxy.gata.intake.metrics.Metrics.Bucket;
import net.peaxy.gata.intake.metrics.Metrics.FailureGroup;
import net.peaxy.gata.intake.metrics.Metrics.FailureSource;
import net.peaxy.gata.intake.metrics.Metrics.ItemTotals;
import net.peaxy.gata.intake.metrics.Metrics.ModelFailureGroup;
import net.peaxy.gata.intake.metrics.Metrics.ModelUse;
import net.peaxy.gata.intake.metrics.Metrics.ProjectCounts;
import net.peaxy.gata.intake.metrics.Metrics.RunOutcome;
import net.peaxy.gata.intake.metrics.Metrics.RunTimes;
import net.peaxy.gata.intake.metrics.Metrics.RunTotals;
import net.peaxy.gata.intake.metrics.Metrics.Scope;
import net.peaxy.gata.intake.metrics.Metrics.SlowRun;
import net.peaxy.gata.intake.metrics.Metrics.SlowSort;
import net.peaxy.gata.intake.metrics.Metrics.StepCoverage;
import net.peaxy.gata.intake.metrics.Metrics.StepMetrics;
import net.peaxy.gata.intake.metrics.Metrics.ThroughputPoint;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only aggregate queries over the fact views of V1_33 (gata_run_facts, gata_attempt_facts,
 * gata_item_facts). The views hold the definitions (what a run's outcome is, which attempts are
 * infrastructure, how errors are grouped), so psql and the API give the same numbers.
 *
 * <p>Each query is written out in full, its optional filters included as
 * {@code (CAST(:x AS type) IS NULL OR column = :x)}, rather than assembled from fragments: the SQL
 * here is exactly what runs and can be pasted into psql, at the cost of repeating the scope
 * conditions. The cast gives the planner a type when the value is null.
 *
 * <p>The views name each step's code beside its id; only the id is read, and {@link Step} gives the
 * code, so the two cannot disagree.
 *
 * <p>Seconds are rounded in SQL to whole numbers ({@code round(...)::bigint}), percentiles taken
 * over {@code float8} because {@code percentile_cont} accepts only that or interval.
 */
@Repository
public class MetricsRepository {

    // ---------------------------------------------------------------- overview

    static final String OVERVIEW_RUNS = """
            SELECT count(*)                                                          AS started,
                   count(*) FILTER (WHERE f.outcome = 'COMPLETED')                   AS completed,
                   count(*) FILTER (WHERE f.has_gaps)                                AS completed_with_gaps,
                   count(*) FILTER (WHERE f.outcome = 'FAILED')                      AS failed,
                   count(*) FILTER (WHERE f.outcome = 'OPEN')                        AS open,
                   count(DISTINCT f.document_id)                                     AS documents,
                   coalesce(sum(f.size_bytes), 0)                                    AS bytes,
                   coalesce(sum(f.pages) FILTER (WHERE f.outcome = 'COMPLETED'), 0)  AS pages,
                   coalesce(sum(f.chunks) FILTER (WHERE f.outcome = 'COMPLETED'), 0) AS chunks,
                   round(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM f.wall_clock)::float8)
                         FILTER (WHERE f.outcome = 'COMPLETED'))::bigint             AS p50_s,
                   round(percentile_cont(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM f.wall_clock)::float8)
                         FILTER (WHERE f.outcome = 'COMPLETED'))::bigint             AS p95_s,
                   round(max(extract(epoch FROM f.wall_clock))
                         FILTER (WHERE f.outcome = 'COMPLETED'))::bigint             AS max_s,
                   round(avg(extract(epoch FROM f.in_steps))
                         FILTER (WHERE f.outcome = 'COMPLETED'))::bigint             AS avg_processing_s,
                   round(avg(extract(epoch FROM f.waiting))
                         FILTER (WHERE f.outcome = 'COMPLETED'))::bigint             AS avg_waiting_s,
                   round(sum(extract(epoch FROM f.in_steps)) FILTER (WHERE f.outcome = 'COMPLETED' AND f.pages > 0)
                         / nullif(sum(f.pages) FILTER (WHERE f.outcome = 'COMPLETED' AND f.pages > 0), 0),
                         1)                                                          AS seconds_per_page
            FROM gata_run_facts f
            WHERE f.created >= :from AND f.created < :to
              AND (CAST(:customerId AS uuid) IS NULL OR f.customer_id = :customerId)
              AND (CAST(:projectId AS uuid) IS NULL OR f.project_id = :projectId)
            """;

    static final String OVERVIEW_ATTEMPTS = """
            SELECT count(*)                                          AS attempts,
                   count(*) FILTER (WHERE a.outcome = 'DONE')        AS done,
                   count(*) FILTER (WHERE a.outcome = 'RETRY')       AS retry,
                   count(*) FILTER (WHERE a.outcome = 'GAVE_UP')     AS gave_up,
                   count(*) FILTER (WHERE a.outcome = 'FAIL')        AS fail,
                   count(*) FILTER (WHERE a.outcome = 'LEASE_LOST')  AS lease_lost,
                   count(*) FILTER (WHERE a.outcome = 'INTERRUPTED') AS interrupted,
                   count(*) FILTER (WHERE a.outcome IS NULL)         AS running
            FROM gata_attempt_facts a
            WHERE a.started_at >= :from AND a.started_at < :to
              AND (CAST(:customerId AS uuid) IS NULL OR a.customer_id = :customerId)
              AND (CAST(:projectId AS uuid) IS NULL OR a.project_id = :projectId)
            """;

    static final String OVERVIEW_ITEMS = """
            SELECT count(*)                                                          AS items,
                   count(*) FILTER (WHERE i.model_call)                              AS model_calls,
                   count(*) FILTER (WHERE i.status = 'FAILED')                       AS failed,
                   round(coalesce(sum(i.duration_ms) FILTER (WHERE i.model_call), 0) / 1000.0)::bigint AS model_s
            FROM gata_item_facts i
            WHERE i.at >= :from AND i.at < :to
              AND (CAST(:customerId AS uuid) IS NULL OR i.customer_id = :customerId)
              AND (CAST(:projectId AS uuid) IS NULL OR i.project_id = :projectId)
            """;

    // ---------------------------------------------------------------- throughput

    /**
     * Every bucket of the scope, empty ones included, so a chart has no gaps to fill. Runs count as
     * started in the bucket they were created in, and as completed or failed in the bucket they
     * ended in, so a busy day shows its finishes even for runs created the day before.
     */
    static final String THROUGHPUT = """
            WITH buckets AS (
                SELECT b AS start
                FROM generate_series(date_trunc(:unit, CAST(:from AS timestamptz), 'UTC'),
                                     CAST(:to AS timestamptz) - interval '1 microsecond',
                                     CAST('1 ' || :unit AS interval), 'UTC') AS b
            ),
            started AS (
                SELECT date_trunc(:unit, f.created, 'UTC') AS start, count(*) AS runs
                FROM gata_run_facts f
                WHERE f.created >= :from AND f.created < :to
                  AND (CAST(:customerId AS uuid) IS NULL OR f.customer_id = :customerId)
                  AND (CAST(:projectId AS uuid) IS NULL OR f.project_id = :projectId)
                GROUP BY 1
            ),
            ended AS (
                SELECT date_trunc(:unit, f.ended_at, 'UTC')                          AS start,
                       count(*) FILTER (WHERE f.outcome = 'COMPLETED')                AS completed,
                       count(*) FILTER (WHERE f.outcome = 'FAILED')                   AS failed,
                       coalesce(sum(f.pages) FILTER (WHERE f.outcome = 'COMPLETED'), 0) AS pages,
                       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM f.wall_clock)::float8)
                             FILTER (WHERE f.outcome = 'COMPLETED'))::bigint          AS p50_s
                FROM gata_run_facts f
                WHERE f.ended_at >= :from AND f.ended_at < :to
                  AND (CAST(:customerId AS uuid) IS NULL OR f.customer_id = :customerId)
                  AND (CAST(:projectId AS uuid) IS NULL OR f.project_id = :projectId)
                GROUP BY 1
            )
            SELECT b.start,
                   coalesce(s.runs, 0)      AS started,
                   coalesce(e.completed, 0) AS completed,
                   coalesce(e.failed, 0)    AS failed,
                   coalesce(e.pages, 0)     AS pages,
                   e.p50_s
            FROM buckets b
            LEFT JOIN started s ON s.start = b.start
            LEFT JOIN ended e ON e.start = b.start
            ORDER BY b.start
            """;

    // ---------------------------------------------------------------- tenants

    /**
     * Every live project of the scope's tenant, including projects without runs in the period, so a
     * quiet project shows as quiet rather than missing.
     */
    static final String TENANTS = """
            WITH runs AS (
                SELECT f.project_id,
                       count(*)                                                          AS started,
                       count(*) FILTER (WHERE f.outcome = 'COMPLETED')                   AS completed,
                       count(*) FILTER (WHERE f.outcome = 'FAILED')                      AS failed,
                       count(*) FILTER (WHERE f.outcome = 'OPEN')                        AS open,
                       coalesce(sum(f.pages) FILTER (WHERE f.outcome = 'COMPLETED'), 0)  AS pages,
                       coalesce(sum(f.chunks) FILTER (WHERE f.outcome = 'COMPLETED'), 0) AS chunks,
                       coalesce(sum(f.size_bytes), 0)                                    AS bytes,
                       round(coalesce(sum(extract(epoch FROM f.in_steps)), 0))::bigint   AS processing_s,
                       max(f.created)                                                    AS last_run_at
                FROM gata_run_facts f
                WHERE f.created >= :from AND f.created < :to
                  AND (CAST(:customerId AS uuid) IS NULL OR f.customer_id = :customerId)
                  AND (CAST(:projectId AS uuid) IS NULL OR f.project_id = :projectId)
                GROUP BY f.project_id
            ),
            docs AS (
                SELECT d.project_id,
                       count(*) FILTER (WHERE d.status = 'ACTIVE')                                 AS documents,
                       count(*) FILTER (WHERE d.status = 'ACTIVE' AND d.active_run_id IS NOT NULL) AS searchable
                FROM gata_documents d
                GROUP BY d.project_id
            )
            SELECT c.id AS customer_id, c.name AS customer, p.id AS project_id, p.name AS project,
                   coalesce(docs.documents, 0)   AS documents,
                   coalesce(docs.searchable, 0)  AS searchable,
                   coalesce(runs.started, 0)     AS started,
                   coalesce(runs.completed, 0)   AS completed,
                   coalesce(runs.failed, 0)      AS failed,
                   coalesce(runs.open, 0)        AS open,
                   coalesce(runs.pages, 0)       AS pages,
                   coalesce(runs.chunks, 0)      AS chunks,
                   coalesce(runs.bytes, 0)       AS bytes,
                   coalesce(runs.processing_s, 0) AS processing_s,
                   runs.last_run_at
            FROM gata_projects p
            JOIN gata_customers c ON c.id = p.customer_id
            LEFT JOIN docs ON docs.project_id = p.id
            LEFT JOIN runs ON runs.project_id = p.id
            WHERE c.deleted_at IS NULL
              AND p.deleted_at IS NULL
              AND (CAST(:customerId AS uuid) IS NULL OR c.id = :customerId)
              AND (CAST(:projectId AS uuid) IS NULL OR p.id = :projectId)
            ORDER BY lower(c.name), c.id, lower(p.name), p.id
            """;

    // ---------------------------------------------------------------- steps

    /**
     * Per step over the attempts started in the period. Pages come from the chunks of the same
     * runs, read once per run, so a step's time can be compared per page across documents of
     * different length.
     */
    static final String STEPS = """
            WITH a AS (
                SELECT x.*
                FROM gata_attempt_facts x
                WHERE x.started_at >= :from AND x.started_at < :to
                  AND (CAST(:customerId AS uuid) IS NULL OR x.customer_id = :customerId)
                  AND (CAST(:projectId AS uuid) IS NULL OR x.project_id = :projectId)
            ),
            pages AS (
                SELECT ch.ingestion_run_id AS run_id, max(ch.last_page_idx) + 1 AS pages
                FROM gata_chunks ch
                WHERE ch.ingestion_run_id IN (SELECT DISTINCT run_id FROM a)
                GROUP BY ch.ingestion_run_id
            )
            SELECT a.step, a.step_code,
                   count(DISTINCT a.run_id)                                    AS runs,
                   count(*)                                                    AS attempts,
                   count(*) FILTER (WHERE a.outcome = 'DONE')                  AS done,
                   count(*) FILTER (WHERE a.outcome = 'RETRY')                 AS retry,
                   count(*) FILTER (WHERE a.outcome = 'GAVE_UP')               AS gave_up,
                   count(*) FILTER (WHERE a.outcome = 'FAIL')                  AS fail,
                   count(*) FILTER (WHERE a.outcome = 'LEASE_LOST')            AS lease_lost,
                   count(*) FILTER (WHERE a.outcome = 'INTERRUPTED')           AS interrupted,
                   count(*) FILTER (WHERE a.outcome IS NULL)                   AS running,
                   round(sum(extract(epoch FROM a.duration)))::bigint          AS attempt_s,
                   round(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM a.duration)::float8)
                         FILTER (WHERE a.outcome = 'DONE'))::bigint            AS p50_s,
                   round(percentile_cont(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM a.duration)::float8)
                         FILTER (WHERE a.outcome = 'DONE'))::bigint            AS p95_s,
                   round(max(extract(epoch FROM a.duration))
                         FILTER (WHERE a.outcome = 'DONE'))::bigint            AS max_s,
                   round(sum(extract(epoch FROM a.duration)) FILTER (WHERE a.outcome = 'DONE' AND pg.pages > 0)
                         / nullif(sum(pg.pages) FILTER (WHERE a.outcome = 'DONE' AND pg.pages > 0), 0),
                         2)                                                    AS seconds_per_page
            FROM a
            LEFT JOIN pages pg ON pg.run_id = a.run_id
            GROUP BY a.step, a.step_code
            ORDER BY a.step
            """;

    // ---------------------------------------------------------------- failures

    /**
     * Distinct failures, most frequent first: failed attempts (shutdowns and lost leases left out
     * unless asked for) and items still failed, grouped by where they happened and their
     * signature. {@code total} is counted before the limit, for each group's share.
     */
    static final String FAILURES = """
            WITH f AS (
                SELECT 'ATTEMPT'                                  AS source,
                       a.step, a.step_code,
                       CAST(NULL AS text)                         AS item_kind,
                       coalesce(a.error_signature, '(no message)') AS signature,
                       a.error, a.terminal, a.run_id, a.document_id, a.project_id,
                       a.started_at                               AS at
                FROM gata_attempt_facts a
                WHERE a.status = 'FAILED'
                  AND (CAST(:infrastructure AS boolean) OR NOT a.infrastructure)
                  AND a.started_at >= :from AND a.started_at < :to
                  AND (CAST(:customerId AS uuid) IS NULL OR a.customer_id = :customerId)
                  AND (CAST(:projectId AS uuid) IS NULL OR a.project_id = :projectId)
                UNION ALL
                SELECT 'ITEM', i.step, i.step_code, i.item_kind,
                       coalesce(i.error_signature, '(no message)'),
                       i.error, false, i.run_id, i.document_id, i.project_id, i.at
                FROM gata_item_facts i
                WHERE i.status = 'FAILED'
                  AND i.at >= :from AND i.at < :to
                  AND (CAST(:customerId AS uuid) IS NULL OR i.customer_id = :customerId)
                  AND (CAST(:projectId AS uuid) IS NULL OR i.project_id = :projectId)
            ),
            g AS (
                SELECT f.source, f.step, f.step_code, f.item_kind, f.signature,
                       count(*)                                         AS occurrences,
                       count(*) FILTER (WHERE f.terminal)               AS terminal,
                       count(DISTINCT f.run_id)                         AS runs,
                       count(DISTINCT f.document_id)                    AS documents,
                       count(DISTINCT f.project_id)                     AS projects,
                       min(f.at)                                        AS first_seen,
                       max(f.at)                                        AS last_seen,
                       (array_agg(f.error ORDER BY f.at DESC))[1]       AS sample_error,
                       (array_agg(f.run_id ORDER BY f.at DESC))[1]      AS sample_run_id
                FROM f
                WHERE (CAST(:source AS text) IS NULL OR f.source = :source)
                  AND (CAST(:step AS integer) IS NULL OR f.step = :step)
                GROUP BY f.source, f.step, f.step_code, f.item_kind, f.signature
            )
            SELECT g.*, sum(g.occurrences) OVER () AS total
            FROM g
            ORDER BY g.occurrences DESC, g.last_seen DESC, g.signature
            LIMIT :limit
            """;

    // ---------------------------------------------------------------- slowest

    static final String SLOWEST = """
            SELECT f.run_id, f.customer, f.project, f.document_id, f.document, f.file_ext, f.outcome, f.pages,
                   f.size_bytes, f.created,
                   round(extract(epoch FROM f.wall_clock))::bigint                 AS wall_s,
                   round(extract(epoch FROM f.in_steps))::bigint                   AS processing_s,
                   round(extract(epoch FROM f.waiting))::bigint                    AS waiting_s,
                   round(extract(epoch FROM f.in_steps) / nullif(f.pages, 0), 2)   AS seconds_per_page,
                   s.step                                                         AS slowest_step,
                   s.step_code                                                    AS slowest_step_code,
                   round(extract(epoch FROM s.total_time))::bigint                AS slowest_step_s
            FROM gata_run_facts f
            LEFT JOIN LATERAL (SELECT t.step, t.step_code, t.total_time
                               FROM gata_run_step_times t
                               WHERE t.run_id = f.run_id
                               ORDER BY t.total_time DESC
                               LIMIT 1) s ON true
            WHERE f.created >= :from AND f.created < :to
              AND (CAST(:customerId AS uuid) IS NULL OR f.customer_id = :customerId)
              AND (CAST(:projectId AS uuid) IS NULL OR f.project_id = :projectId)
              AND (CAST(:outcome AS text) IS NULL OR f.outcome = :outcome)
            ORDER BY CASE CAST(:sort AS text)
                         WHEN 'PROCESSING' THEN extract(epoch FROM f.in_steps)
                         WHEN 'PER_PAGE'   THEN extract(epoch FROM f.in_steps) / nullif(f.pages, 0)
                         ELSE extract(epoch FROM f.wall_clock)
                     END DESC NULLS LAST, f.run_id
            LIMIT :limit
            """;

    // ---------------------------------------------------------------- models

    static final String MODELS = """
            SELECT i.step, i.step_code, i.item_kind, i.model,
                   count(*)                                                     AS items,
                   count(*) FILTER (WHERE i.model_call)                         AS model_calls,
                   count(*) FILTER (WHERE i.status = 'FAILED')                  AS failed,
                   round(coalesce(sum(i.duration_ms) FILTER (WHERE i.model_call), 0) / 1000.0)::bigint AS model_s,
                   round(percentile_cont(0.5) WITHIN GROUP (ORDER BY i.duration_ms::float8)
                         FILTER (WHERE i.model_call))::bigint                   AS p50_ms,
                   round(percentile_cont(0.95) WITHIN GROUP (ORDER BY i.duration_ms::float8)
                         FILTER (WHERE i.model_call))::bigint                   AS p95_ms,
                   sum(i.output_tokens)                                         AS output_tokens
            FROM gata_item_facts i
            WHERE i.at >= :from AND i.at < :to
              AND (CAST(:customerId AS uuid) IS NULL OR i.customer_id = :customerId)
              AND (CAST(:projectId AS uuid) IS NULL OR i.project_id = :projectId)
            GROUP BY i.step, i.step_code, i.item_kind, i.model
            ORDER BY model_s DESC, i.step, i.item_kind, i.model NULLS LAST
            """;

    // ---------------------------------------------------------------- coverage

    /**
     * Step results of the runs created in the period, by step. avg(coverage) skips the NULL of steps
     * without items, so a step without items has a NULL average rather than 0.
     */
    static final String COVERAGE = """
            SELECT r.step, r.step_code,
                   count(*)                                                  AS results,
                   count(*) FILTER (WHERE r.status = 'DONE')                 AS done,
                   count(*) FILTER (WHERE r.status = 'PARTIAL')              AS partial,
                   count(*) FILTER (WHERE r.status = 'SKIPPED')              AS skipped,
                   count(*) FILTER (WHERE r.status = 'FAILED')               AS failed,
                   round(avg(r.coverage), 4)                                 AS avg_coverage,
                   count(*) FILTER (WHERE r.coverage < 1)                    AS below_full,
                   count(r.coverage)                                         AS with_coverage,
                   coalesce(sum(r.items_total), 0)                           AS items_total,
                   coalesce(sum(r.items_ok), 0)                              AS items_ok,
                   coalesce(sum(r.items_failed), 0)                          AS items_failed,
                   coalesce(sum(r.items_skipped), 0)                         AS items_skipped,
                   round(sum(r.items_ok)::numeric
                         / nullif(sum(r.items_total - r.items_skipped), 0), 4) AS item_coverage
            FROM gata_step_result_facts r
            WHERE r.run_created >= :from AND r.run_created < :to
              AND (CAST(:customerId AS uuid) IS NULL OR r.customer_id = :customerId)
              AND (CAST(:projectId AS uuid) IS NULL OR r.project_id = :projectId)
            GROUP BY r.step, r.step_code
            ORDER BY r.step
            """;

    // ---------------------------------------------------------------- model failures

    /**
     * Failed calls written in the period, grouped by step, kind and model. The total over every
     * group comes with each row (a window over the grouped rows), so the share needs no second query.
     */
    static final String MODEL_FAILURES = """
            SELECT f.step, f.step_code, f.kind, f.model,
                   count(*)                                                       AS calls,
                   sum(count(*)) OVER ()                                          AS total,
                   count(DISTINCT f.run_id::text || ' ' || f.item_key)            AS items,
                   count(DISTINCT f.run_id)                                       AS runs,
                   count(DISTINCT f.document_id)                                  AS documents,
                   round(percentile_cont(0.5) WITHIN GROUP (ORDER BY f.duration_ms::float8))::bigint AS p50_ms,
                   min(f.created)                                                 AS first_seen,
                   max(f.created)                                                 AS last_seen
            FROM gata_llm_failure_facts f
            WHERE f.created >= :from AND f.created < :to
              AND (CAST(:customerId AS uuid) IS NULL OR f.customer_id = :customerId)
              AND (CAST(:projectId AS uuid) IS NULL OR f.project_id = :projectId)
              AND (CAST(:step AS integer) IS NULL OR f.step = :step)
            GROUP BY f.step, f.step_code, f.kind, f.model
            ORDER BY calls DESC, f.step, f.kind, f.model
            LIMIT :limit
            """;

    private final JdbcClient jdbc;

    public MetricsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- queries

    public RunTotalsAndTimes runs(Scope scope) {
        return jdbc.sql(OVERVIEW_RUNS).params(params(scope)).query((rs, n) -> {
            int completed = rs.getInt("completed");
            int failed = rs.getInt("failed");
            RunTotals totals = new RunTotals(rs.getInt("started"), completed, rs.getInt("completed_with_gaps"),
                    failed, rs.getInt("open"),
                    Metrics.percentOrNull(completed, completed + failed), rs.getInt("documents"),
                    rs.getLong("bytes"), rs.getLong("pages"), rs.getLong("chunks"));
            RunTimes times = new RunTimes(completed, nullableLong(rs, "p50_s"), nullableLong(rs, "p95_s"),
                    nullableLong(rs, "max_s"), nullableLong(rs, "avg_processing_s"),
                    nullableLong(rs, "avg_waiting_s"), rs.getBigDecimal("seconds_per_page"));
            return new RunTotalsAndTimes(totals, times);
        }).single();
    }

    /** Both parts of the run query, read in one pass so they describe the same runs. */
    public record RunTotalsAndTimes(RunTotals totals, RunTimes times) {
    }

    public AttemptTotals attempts(Scope scope) {
        return jdbc.sql(OVERVIEW_ATTEMPTS).params(params(scope)).query((rs, n) -> {
            int retry = rs.getInt("retry");
            int gaveUp = rs.getInt("gave_up");
            int fail = rs.getInt("fail");
            int leaseLost = rs.getInt("lease_lost");
            int interrupted = rs.getInt("interrupted");
            int running = rs.getInt("running");
            int attempts = rs.getInt("attempts");
            int judged = attempts - leaseLost - interrupted - running;
            return new AttemptTotals(attempts, rs.getInt("done"), retry, gaveUp, fail, leaseLost, interrupted, running,
                    Metrics.percentOrNull(retry + gaveUp + fail, judged));
        }).single();
    }

    public ItemTotals items(Scope scope) {
        return jdbc.sql(OVERVIEW_ITEMS).params(params(scope)).query((rs, n) -> {
            int items = rs.getInt("items");
            int failed = rs.getInt("failed");
            return new ItemTotals(items, rs.getInt("model_calls"), failed, rs.getLong("model_s"),
                    Metrics.percentOrNull(failed, items));
        }).single();
    }

    public List<ThroughputPoint> throughput(Scope scope, Bucket bucket) {
        Map<String, Object> params = params(scope);
        params.put("unit", bucket.sqlUnit());
        return jdbc.sql(THROUGHPUT).params(params)
                .query((rs, n) -> new ThroughputPoint(instant(rs, "start"), rs.getInt("started"),
                        rs.getInt("completed"), rs.getInt("failed"), rs.getLong("pages"),
                        nullableLong(rs, "p50_s")))
                .list();
    }

    public List<TenantRow> tenants(Scope scope) {
        return jdbc.sql(TENANTS).params(params(scope))
                .query((rs, n) -> new TenantRow(rs.getObject("customer_id", UUID.class), rs.getString("customer"),
                        rs.getObject("project_id", UUID.class), rs.getString("project"),
                        new ProjectCounts(rs.getInt("documents"), rs.getInt("searchable"), rs.getInt("started"),
                                rs.getInt("completed"), rs.getInt("failed"), rs.getInt("open"),
                                rs.getLong("pages"), rs.getLong("chunks"), rs.getLong("bytes"),
                                rs.getLong("processing_s"), instant(rs, "last_run_at"))))
                .list();
    }

    /** One project row of {@link #TENANTS}, in customer order; the service nests them. */
    public record TenantRow(UUID customerId, String customer, UUID projectId, String project, ProjectCounts counts) {
    }

    /** Steps without share or items; the service adds both. */
    public List<StepMetrics> steps(Scope scope) {
        return jdbc.sql(STEPS).params(params(scope))
                .query((rs, n) -> new StepMetrics(Step.of(rs.getInt("step")), rs.getInt("runs"),
                        rs.getInt("attempts"), rs.getInt("done"), rs.getInt("retry"), rs.getInt("gave_up"),
                        rs.getInt("fail"), rs.getInt("lease_lost"), rs.getInt("interrupted"), rs.getInt("running"),
                        rs.getLong("attempt_s"), BigDecimal.ZERO, nullableLong(rs, "p50_s"),
                        nullableLong(rs, "p95_s"), nullableLong(rs, "max_s"), rs.getBigDecimal("seconds_per_page"),
                        null))
                .list();
    }

    /**
     * Top failure groups and the number of failures they were ranked from.
     *
     * @param infrastructure include LEASE_LOST and INTERRUPTED attempts
     */
    public RankedFailures failures(Scope scope, @Nullable FailureSource source, @Nullable Step step,
                                   boolean infrastructure, int limit) {
        Map<String, Object> params = params(scope);
        params.put("source", source == null ? null : source.name());
        params.put("step", id(step));
        params.put("infrastructure", infrastructure);
        params.put("limit", limit);
        int[] total = {0};
        List<FailureGroup> groups = jdbc.sql(FAILURES).params(params).query((rs, n) -> {
            total[0] = rs.getInt("total");
            int occurrences = rs.getInt("occurrences");
            return new FailureGroup(n + 1, FailureSource.valueOf(rs.getString("source")),
                    Step.of(rs.getInt("step")), rs.getString("item_kind"), rs.getString("signature"), occurrences,
                    BigDecimal.ZERO, rs.getInt("terminal"), rs.getInt("runs"), rs.getInt("documents"),
                    rs.getInt("projects"), instant(rs, "first_seen"), instant(rs, "last_seen"),
                    nonNull(rs.getString("sample_error")), rs.getObject("sample_run_id", UUID.class));
        }).list();
        // The share needs the total, which arrives with every row; set it once all rows are read.
        List<FailureGroup> shared = groups.stream()
                .map(g -> new FailureGroup(g.rank(), g.source(), g.step(), g.itemKind(), g.signature(),
                        g.occurrences(), Metrics.percent(g.occurrences(), total[0]), g.terminal(), g.runs(),
                        g.documents(), g.projects(), g.firstSeen(), g.lastSeen(), g.sampleError(), g.sampleRunId()))
                .toList();
        return new RankedFailures(total[0], shared);
    }

    public record RankedFailures(int occurrences, List<FailureGroup> groups) {
    }

    public List<SlowRun> slowest(Scope scope, @Nullable RunOutcome outcome, SlowSort sort, int limit) {
        Map<String, Object> params = params(scope);
        params.put("outcome", outcome == null ? null : outcome.name());
        params.put("sort", sort.name());
        params.put("limit", limit);
        return jdbc.sql(SLOWEST).params(params)
                .query((rs, n) -> new SlowRun(rs.getObject("run_id", UUID.class), rs.getString("customer"),
                        rs.getString("project"), rs.getObject("document_id", UUID.class), rs.getString("document"),
                        rs.getString("file_ext"), RunOutcome.valueOf(rs.getString("outcome")),
                        rs.getObject("pages", Integer.class), rs.getLong("size_bytes"), rs.getLong("wall_s"),
                        rs.getLong("processing_s"), rs.getLong("waiting_s"), rs.getBigDecimal("seconds_per_page"),
                        nullableStep(rs, "slowest_step"), nullableLong(rs, "slowest_step_s"), instant(rs, "created")))
                .list();
    }

    public List<ModelUse> models(Scope scope) {
        return jdbc.sql(MODELS).params(params(scope))
                .query((rs, n) -> new ModelUse(Step.of(rs.getInt("step")), rs.getString("item_kind"),
                        rs.getString("model"), rs.getInt("items"),
                        rs.getInt("model_calls"), rs.getInt("failed"), rs.getLong("model_s"),
                        nullableLong(rs, "p50_ms"), nullableLong(rs, "p95_ms"), nullableLong(rs, "output_tokens")))
                .list();
    }

    public List<StepCoverage> coverage(Scope scope) {
        return jdbc.sql(COVERAGE).params(params(scope))
                .query((rs, n) -> new StepCoverage(Step.of(rs.getInt("step")), rs.getInt("results"),
                        rs.getInt("done"), rs.getInt("partial"), rs.getInt("skipped"), rs.getInt("failed"),
                        rs.getBigDecimal("avg_coverage"), rs.getInt("below_full"),
                        Metrics.percentOrNull(rs.getInt("below_full"), rs.getInt("with_coverage")),
                        rs.getLong("items_total"), rs.getLong("items_ok"), rs.getLong("items_failed"),
                        rs.getLong("items_skipped"), rs.getBigDecimal("item_coverage")))
                .list();
    }

    /** The top failure groups and the number of calls they were ranked from. */
    public RankedModelFailures modelFailures(Scope scope, @Nullable Step step, int limit) {
        Map<String, Object> params = params(scope);
        params.put("step", id(step));
        params.put("limit", limit);
        long[] total = {0};
        List<ModelFailureGroup> groups = jdbc.sql(MODEL_FAILURES).params(params).query((rs, n) -> {
            total[0] = rs.getLong("total");
            int calls = rs.getInt("calls");
            return new ModelFailureGroup(Step.of(rs.getInt("step")), rs.getString("kind"),
                    rs.getString("model"), calls, BigDecimal.ZERO, rs.getInt("items"), rs.getInt("runs"),
                    rs.getInt("documents"), nullableLong(rs, "p50_ms"), instant(rs, "first_seen"),
                    instant(rs, "last_seen"));
        }).list();
        // As in failures(): the share needs the total, which arrives with every row.
        List<ModelFailureGroup> shared = groups.stream()
                .map(g -> new ModelFailureGroup(g.step(), g.kind(), g.model(), g.calls(),
                        Metrics.percent(g.calls(), total[0]), g.items(), g.runs(), g.documents(), g.p50Ms(),
                        g.firstSeen(), g.lastSeen()))
                .toList();
        return new RankedModelFailures((int) total[0], shared);
    }

    public record RankedModelFailures(int calls, List<ModelFailureGroup> groups) {
    }

    // ---------------------------------------------------------------- helpers

    /**
     * The scope as parameters. A HashMap because Map.of rejects the null that means "every
     * customer". The PostgreSQL driver binds OffsetDateTime as timestamptz; it does not accept
     * Instant.
     */
    private static Map<String, Object> params(Scope scope) {
        Map<String, Object> params = new HashMap<>();
        params.put("from", scope.from().atOffset(ZoneOffset.UTC));
        params.put("to", scope.to().atOffset(ZoneOffset.UTC));
        params.put("customerId", scope.customerId());
        params.put("projectId", scope.projectId());
        return params;
    }

    /** The step's id, or null for "every step". */
    private static @Nullable Integer id(@Nullable Step step) {
        return step == null ? null : step.id();
    }

    private static @Nullable Step nullableStep(ResultSet rs, String column) throws SQLException {
        Integer id = rs.getObject(column, Integer.class);
        return id == null ? null : Step.of(id);
    }

    private static @Nullable Long nullableLong(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, Long.class);
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String nonNull(@Nullable String value) {
        return value == null ? "" : value;
    }
}
