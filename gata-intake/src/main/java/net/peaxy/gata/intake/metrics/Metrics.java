package net.peaxy.gata.intake.metrics;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Requests and responses of the metrics endpoints ({@link MetricsController}).
 *
 * <p>Same conventions as {@code PipelineStatus}: durations are whole seconds ({@code ...Seconds})
 * or milliseconds for single model calls ({@code ...Ms}), times are UTC instants, percentages are
 * 0 to 100 with one decimal, and null means "does not apply" (a percentile of no runs). A step is
 * written as its id ({@code "step": 600}) with its code beside it ({@code "stepCode": "questions"}).
 *
 * <p>Every metric is computed over a {@link Scope}: a period and, optionally, one customer or one
 * project. Which timestamp falls in the period depends on what is counted and is stated on each
 * record: runs by when they were created, finished runs by when they ended, attempts by when they
 * started, model items by when their result was written.
 *
 * <p>The request parameters' values ({@link Bucket}, {@link FailureSource}, {@link SlowSort},
 * {@link RunOutcome}) are catalogued, so a dashboard builds its filters from {@code /api/v1/enums}.
 */
public final class Metrics {

    private Metrics() {
    }

    // ---------------------------------------------------------------- request

    /**
     * Period and tenant of a metrics request. {@code from} is inclusive, {@code to} exclusive.
     *
     * @param customerId only this customer's projects; null for all
     * @param projectId  only this project; null for all (with a customer, a project of another
     *                   customer simply matches nothing)
     */
    public record Scope(Instant from, Instant to, @Nullable UUID customerId, @Nullable UUID projectId) {

        /** Period when the request gives no {@code from}: the week up to {@code to}. */
        public static final Duration DEFAULT_SPAN = Duration.ofDays(7);

        /**
         * Longest period. A year and a bit covers year-over-year questions, and keeps a request
         * from scanning every row the database has by accident.
         */
        public static final Duration MAX_SPAN = Duration.ofDays(400);

        public Scope {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            if (!from.isBefore(to)) {
                throw new IllegalArgumentException("from must be before to");
            }
            if (Duration.between(from, to).compareTo(MAX_SPAN) > 0) {
                throw new IllegalArgumentException("The period may be at most " + MAX_SPAN.toDays() + " days");
            }
        }

        /** The scope of a request: missing {@code to} is now, missing {@code from} is a week before {@code to}. */
        public static Scope of(@Nullable Instant from, @Nullable Instant to, @Nullable UUID customerId,
                               @Nullable UUID projectId, Clock clock) {
            Instant end = to != null ? to : clock.instant();
            Instant start = from != null ? from : end.minus(DEFAULT_SPAN);
            return new Scope(start, end, customerId, projectId);
        }

        public Duration span() {
            return Duration.between(from, to);
        }
    }

    /**
     * Width of a throughput point. The name is what PostgreSQL's {@code date_trunc} takes, so the
     * repository passes it through without a mapping that could drift.
     */
    @Catalogued(name = "metricsBucket", description = "Width of a throughput point in the metrics.")
    public enum Bucket implements CodedValue {

        HOUR(Duration.ofHours(1), "Hour", "One point per hour."),
        DAY(Duration.ofDays(1), "Day", "One point per day (UTC)."),
        WEEK(Duration.ofDays(7), "Week", "One point per week, starting Monday (UTC).");

        /** Most points one request returns: a week of hours is 168, a year of days 366. */
        public static final int MAX_POINTS = 1_000;

        private final Duration width;
        private final String label;
        private final String description;

        Bucket(Duration width, String label, String description) {
            this.width = width;
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }

        public Duration width() {
            return width;
        }

        /** Unit for {@code date_trunc} and {@code generate_series}: hour, day, or week. */
        public String sqlUnit() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        /** Points a scope produces, the partial first and last buckets included. */
        public long points(Scope scope) {
            return scope.span().toSeconds() / width.toSeconds() + 2;
        }
    }

    /** Where a failure was recorded. */
    @Catalogued(name = "failureSource", description = "Where a failure in the metrics was recorded.")
    public enum FailureSource implements CodedValue {

        /** A step attempt that failed (gata_attempt_facts). */
        ATTEMPT("Step attempt",
                "A step attempt that failed."),
        /** One item of a model step that is still failed (gata_item_facts). */
        ITEM("Item",
                "One item of a model step that is still failed.");

        private final String label;
        private final String description;

        FailureSource(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    /** Order of {@code GET /metrics/slowest}. */
    @Catalogued(name = "slowSort", description = "How the slowest runs are ordered.")
    public enum SlowSort implements CodedValue {

        /** Creation to end: what a person waiting for the document saw. */
        WALL_CLOCK("Wall clock",
                "Creation to end: what a person waiting for the document saw."),
        /** Time in step attempts: what workers spent, queues and holds left out. */
        PROCESSING("Processing",
                "Time in step attempts: what workers spent, queues and holds left out."),
        /** Processing per page: long documents are not slow just for being long. */
        PER_PAGE("Per page",
                "Processing time per page: long documents are not slow just for being long.");

        private final String label;
        private final String description;

        SlowSort(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    /** Run outcomes as gata_run_facts derives them. */
    @Catalogued(name = "runOutcome", description = "Where a run stands in the metrics.")
    public enum RunOutcome implements CodedValue {

        COMPLETED("Completed",
                "The run reached its last step."),
        FAILED("Failed",
                "The run stopped on a failed step."),
        OPEN("Open",
                "The run is still waiting or being processed.");

        private final String label;
        private final String description;

        RunOutcome(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    // ---------------------------------------------------------------- overview

    /** Headline numbers of a period: the tiles at the top of both pages. */
    public record Overview(Scope scope, Instant at, RunTotals runs, RunTimes completedRunTimes,
                           AttemptTotals attempts, ItemTotals items) {
    }

    /**
     * Runs created in the period and where each stands now.
     *
     * @param completedWithGaps completed runs with a PARTIAL or SKIPPED step; included in {@code completed}
     * @param successPercent completed of completed plus failed; null when none has finished
     * @param documents      distinct documents among the runs
     * @param bytes          size of the versions the runs process
     * @param pages          pages of the completed runs
     * @param chunks         chunks of the completed runs
     */
    public record RunTotals(int started, int completed, int completedWithGaps, int failed, int open,
                            @Nullable BigDecimal successPercent,
                            int documents, long bytes, long pages, long chunks) {
    }

    /**
     * Times of the completed runs among those created in the period.
     *
     * @param secondsPerPage processing time per page, over completed runs that have pages
     */
    public record RunTimes(int runs, @Nullable Long p50Seconds, @Nullable Long p95Seconds,
                           @Nullable Long maxSeconds, @Nullable Long avgProcessingSeconds,
                           @Nullable Long avgWaitingSeconds, @Nullable BigDecimal secondsPerPage) {
    }

    /**
     * Step attempts started in the period, by outcome.
     *
     * @param problemPercent attempts that failed because of the document or a model (RETRY,
     *                       GAVE_UP, FAIL) of the finished attempts that were not infrastructure
     *                       (LEASE_LOST, INTERRUPTED); null when there are none
     */
    public record AttemptTotals(int attempts, int done, int retry, int gaveUp, int fail, int leaseLost,
                                int interrupted, int running, @Nullable BigDecimal problemPercent) {
    }

    /**
     * Items of model steps whose result was written in the period.
     *
     * @param failed items still failed (a later success replaces the failure)
     */
    public record ItemTotals(int items, int modelCalls, int failed, long modelSeconds,
                             @Nullable BigDecimal failedPercent) {
    }

    // ---------------------------------------------------------------- throughput

    public record Throughput(Scope scope, Bucket bucket, List<ThroughputPoint> points) {

        public Throughput {
            points = List.copyOf(points);
        }
    }

    /**
     * One bucket: runs created in it, and runs that ended in it.
     *
     * @param start          bucket start, truncated to the hour, day, or Monday (UTC); the first
     *                       bucket may start before the scope
     * @param pagesCompleted pages of the runs that completed in the bucket
     * @param p50Seconds     median wall clock of the runs that completed in the bucket
     */
    public record ThroughputPoint(Instant start, int started, int completed, int failed, long pagesCompleted,
                                  @Nullable Long p50Seconds) {
    }

    // ---------------------------------------------------------------- tenants

    public record Tenants(Scope scope, List<CustomerRollup> customers) {

        public Tenants {
            customers = List.copyOf(customers);
        }
    }

    /** A customer with its projects; {@code totals} adds up the projects. */
    public record CustomerRollup(UUID customerId, String customer, ProjectCounts totals,
                                 List<ProjectRollup> projects) {

        public CustomerRollup {
            projects = List.copyOf(projects);
        }
    }

    public record ProjectRollup(UUID projectId, String project, ProjectCounts counts) {
    }

    /**
     * Inventory now, and the runs created in the period.
     *
     * @param documents         ACTIVE documents now, whatever the period
     * @param searchable        ACTIVE documents with a completed run (what search sees)
     * @param processingSeconds time in step attempts of the period's runs
     * @param lastRunAt         newest run created in the period
     */
    public record ProjectCounts(int documents, int searchable, int runsStarted, int completed, int failed, int open,
                                long pages, long chunks, long bytes, long processingSeconds,
                                @Nullable Instant lastRunAt) {

        public static final ProjectCounts ZERO = new ProjectCounts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null);

        public ProjectCounts plus(ProjectCounts o) {
            Instant last = lastRunAt == null ? o.lastRunAt
                    : o.lastRunAt == null || lastRunAt.isAfter(o.lastRunAt) ? lastRunAt : o.lastRunAt;
            return new ProjectCounts(documents + o.documents, searchable + o.searchable, runsStarted + o.runsStarted,
                    completed + o.completed, failed + o.failed, open + o.open, pages + o.pages, chunks + o.chunks,
                    bytes + o.bytes, processingSeconds + o.processingSeconds, last);
        }
    }

    // ---------------------------------------------------------------- steps

    /**
     * @param attemptSeconds every attempt of the period, all steps together; the base of each
     *                       step's {@code sharePercent}
     */
    public record Steps(Scope scope, long attemptSeconds, List<StepMetrics> steps) {

        public Steps {
            steps = List.copyOf(steps);
        }
    }

    /**
     * One step over the attempts started in the period.
     *
     * @param runs           runs with an attempt of the step
     * @param attemptSeconds time in all attempts, failed ones included: what the step costs
     * @param sharePercent   attemptSeconds of all steps' attempt time
     * @param p50Seconds     median of the attempts that finished the step (DONE)
     * @param secondsPerPage time of DONE attempts per page, over runs with pages
     * @param items          model items of the step; null for steps without them
     */
    public record StepMetrics(Step step, int runs, int attempts, int done, int retry, int gaveUp,
                              int fail, int leaseLost, int interrupted, int running, long attemptSeconds,
                              BigDecimal sharePercent, @Nullable Long p50Seconds, @Nullable Long p95Seconds,
                              @Nullable Long maxSeconds, @Nullable BigDecimal secondsPerPage,
                              @Nullable StepItems items) {


        /** The step's code beside its id, which JSON writes as {@code step}. */
        @JsonProperty
        public String stepCode() {
            return step.code();
        }

        StepMetrics withShare(long totalSeconds) {
            return new StepMetrics(step, runs, attempts, done, retry, gaveUp, fail, leaseLost, interrupted,
                    running, attemptSeconds, percent(attemptSeconds, totalSeconds), p50Seconds, p95Seconds,
                    maxSeconds, secondsPerPage, items);
        }

        StepMetrics withItems(@Nullable StepItems stepItems) {
            return new StepMetrics(step, runs, attempts, done, retry, gaveUp, fail, leaseLost, interrupted,
                    running, attemptSeconds, sharePercent, p50Seconds, p95Seconds, maxSeconds, secondsPerPage,
                    stepItems);
        }
    }

    /** Model items of one step, all kinds and models together. */
    public record StepItems(int items, int modelCalls, int failed, long modelSeconds) {

        StepItems plus(StepItems o) {
            return new StepItems(items + o.items, modelCalls + o.modelCalls, failed + o.failed,
                    modelSeconds + o.modelSeconds);
        }
    }

    // ---------------------------------------------------------------- failures

    /**
     * @param occurrences every failure matching the filters, before the limit; the base of each
     *                    group's {@code sharePercent}
     */
    public record Failures(Scope scope, int occurrences, List<FailureGroup> top) {

        public Failures {
            top = List.copyOf(top);
        }
    }

    /**
     * One distinct failure: a signature at a step.
     *
     * @param rank        1 for the most frequent
     * @param itemKind    for ITEM failures, the kind of item (IMAGE, TABLE, ...)
     * @param signature   the error with its variable parts replaced; what is grouped on
     * @param terminal    occurrences that stopped a run (FAIL, GAVE_UP); always 0 for items
     * @param sampleError the newest occurrence's message as written
     * @param sampleRunId the newest occurrence's run, for GET /pipeline/runs/{runId}/attempts
     */
    public record FailureGroup(int rank, FailureSource source, Step step, @Nullable String itemKind,
                               String signature, int occurrences, BigDecimal sharePercent, int terminal, int runs,
                               int documents, int projects, Instant firstSeen, Instant lastSeen, String sampleError,
                               UUID sampleRunId) {

        /** The step's code beside its id, which JSON writes as {@code step}. */
        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    // ---------------------------------------------------------------- slowest

    public record SlowRuns(Scope scope, SlowSort sort, @Nullable RunOutcome outcome, List<SlowRun> runs) {

        public SlowRuns {
            runs = List.copyOf(runs);
        }
    }

    /**
     * A run created in the period, with the step it spent most time in.
     *
     * @param pages          null before step 400 has written chunks
     * @param secondsPerPage processing seconds per page; null without pages
     */
    public record SlowRun(UUID runId, String customer, String project, UUID documentId, String document,
                          String fileExt, RunOutcome outcome, @Nullable Integer pages, long sizeBytes,
                          long wallSeconds, long processingSeconds, long waitingSeconds,
                          @Nullable BigDecimal secondsPerPage, @Nullable Step slowestStep,
                          @Nullable Long slowestStepSeconds, Instant created) {

        /** The slowest step's code beside its id; null when the run has no attempt yet. */
        @JsonProperty
        public @Nullable String slowestStepCode() {
            return slowestStep == null ? null : slowestStep.code();
        }
    }

    // ---------------------------------------------------------------- models

    /** Model use, the kinds and models that took most model time first. */
    public record Models(Scope scope, List<ModelUse> uses) {

        public Models {
            uses = List.copyOf(uses);
        }
    }

    /**
     * Model use of one item kind and model, over items written in the period.
     *
     * @param outputTokens tokens the server reported; images and tables report them only for
     *                     failed answers, so compare within a kind, not across kinds
     */
    public record ModelUse(Step step, String itemKind, @Nullable String model, int items,
                           int modelCalls, int failed, long modelSeconds, @Nullable Long p50Ms, @Nullable Long p95Ms,
                           @Nullable Long outputTokens) {

        /** The step's code beside its id, which JSON writes as {@code step}. */
        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    // ---------------------------------------------------------------- coverage

    /** Step results of the runs created in the period, by step. */
    public record Coverage(Scope scope, List<StepCoverage> steps) {

        public Coverage {
            steps = List.copyOf(steps);
        }
    }

    /**
     * How well one step did over the runs created in the period, from their step results. Counts
     * are where the runs stand now: a gap filled by a refresh since no longer counts.
     *
     * @param results          runs with a result for the step
     * @param avgCoverage      mean of the runs' coverage, each run weighing the same; null when the
     *                         step has no items (parsing, chunking)
     * @param belowFull        runs whose coverage is below 1: the runs a gap refresh would touch
     * @param belowFullPercent belowFull of the runs with a coverage; null when none has one
     * @param itemCoverage     items OK of the items meant to be processed, over every run together, so
     *                         a large document weighs more than a small one; null without items
     */
    public record StepCoverage(Step step, int results, int done, int partial, int skipped,
                               int failed, @Nullable BigDecimal avgCoverage, int belowFull,
                               @Nullable BigDecimal belowFullPercent, long itemsTotal, long itemsOk, long itemsFailed,
                               long itemsSkipped, @Nullable BigDecimal itemCoverage) {

        /** The step's code beside its id, which JSON writes as {@code step}. */
        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    // ---------------------------------------------------------------- model failures

    /**
     * Model calls still failed, grouped by step, kind and model, most calls first.
     *
     * @param calls every failed call matching the filters, the base of each group's {@code sharePercent}
     */
    public record ModelFailures(Scope scope, int calls, List<ModelFailureGroup> groups) {

        public ModelFailures {
            groups = List.copyOf(groups);
        }
    }

    /**
     * Failed calls of one step, kind and model, from gata_llm_failures. A cut-off item has two
     * calls (the first and the retry with another seed), so {@code items} is at most {@code calls}.
     *
     * @param items failed items: distinct run and item
     * @param p50Ms median time of the failed calls; for TIMED_OUT that is the request timeout
     */
    public record ModelFailureGroup(Step step, String kind, String model, int calls,
                                    BigDecimal sharePercent, int items, int runs, int documents, @Nullable Long p50Ms,
                                    Instant firstSeen, Instant lastSeen) {

        /** The step's code beside its id, which JSON writes as {@code step}. */
        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    // ---------------------------------------------------------------- helpers

    /** part of whole as a percentage with one decimal; 0 when whole is 0, so tiles never show null. */
    static BigDecimal percent(long part, long whole) {
        if (whole <= 0) {
            return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(part * 100L).divide(BigDecimal.valueOf(whole), 1, RoundingMode.HALF_UP);
    }

    /** As {@link #percent} but null when whole is 0: "no data" rather than "0 %". */
    static @Nullable BigDecimal percentOrNull(long part, long whole) {
        return whole <= 0 ? null : percent(part, whole);
    }
}
