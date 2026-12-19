package net.peaxy.gata.intake.metrics;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.metrics.Metrics.Bucket;
import net.peaxy.gata.intake.metrics.Metrics.Coverage;
import net.peaxy.gata.intake.metrics.Metrics.CustomerRollup;
import net.peaxy.gata.intake.metrics.Metrics.FailureSource;
import net.peaxy.gata.intake.metrics.Metrics.Failures;
import net.peaxy.gata.intake.metrics.Metrics.ModelFailures;
import net.peaxy.gata.intake.metrics.Metrics.ModelUse;
import net.peaxy.gata.intake.metrics.Metrics.Models;
import net.peaxy.gata.intake.metrics.Metrics.Overview;
import net.peaxy.gata.intake.metrics.Metrics.ProjectCounts;
import net.peaxy.gata.intake.metrics.Metrics.ProjectRollup;
import net.peaxy.gata.intake.metrics.Metrics.RunOutcome;
import net.peaxy.gata.intake.metrics.Metrics.Scope;
import net.peaxy.gata.intake.metrics.Metrics.SlowRuns;
import net.peaxy.gata.intake.metrics.Metrics.SlowSort;
import net.peaxy.gata.intake.metrics.Metrics.StepItems;
import net.peaxy.gata.intake.metrics.Metrics.StepMetrics;
import net.peaxy.gata.intake.metrics.Metrics.Steps;
import net.peaxy.gata.intake.metrics.Metrics.Tenants;
import net.peaxy.gata.intake.metrics.Metrics.Throughput;
import net.peaxy.gata.intake.metrics.MetricsRepository.RankedFailures;
import net.peaxy.gata.intake.metrics.MetricsRepository.RankedModelFailures;
import net.peaxy.gata.intake.metrics.MetricsRepository.RunTotalsAndTimes;
import net.peaxy.gata.intake.metrics.MetricsRepository.TenantRow;
import net.peaxy.gata.intake.security.access.AccessGuard;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Metrics for the dashboard and the improvement page: read-only, never changes anything. Errors
 * are ResponseStatusException like the pipeline status API, rendered as problem details.
 *
 * <p>Every metric is computed over the {@link Scope} that {@link #scope} builds, and that is where
 * the caller's key is applied: every endpoint goes through it, so no query can see past it.
 */
@Service
public class MetricsService {

    /** Most rows of a ranked list (failures, slowest runs). Ten is the default; a hundred is plenty for export. */
    static final int MAX_LIMIT = 100;

    private final MetricsRepository repository;
    private final AccessGuard access;
    private final Clock clock;

    /** The constructor Spring uses; {@code @Autowired} because a second one exists for tests. */
    @Autowired
    public MetricsService(MetricsRepository repository, AccessGuard access) {
        this(repository, access, Clock.systemUTC());
    }

    /** For tests: a fixed clock makes default periods and {@code at} predictable. */
    MetricsService(MetricsRepository repository, AccessGuard access, Clock clock) {
        this.repository = repository;
        this.access = access;
        this.clock = clock;
    }

    /**
     * The request's scope, with defaults applied and held to the caller's key: a customer key gets
     * its customer, a project key its project, whatever {@code customerId} and {@code projectId} say.
     * 400 for a reversed or too long period, checked first so it does not depend on the ids; 404 for
     * an id the key cannot reach.
     */
    public Scope scope(@Nullable Instant from, @Nullable Instant to, @Nullable UUID customerId,
                       @Nullable UUID projectId) {
        Scope period;
        try {
            period = Scope.of(from, to, null, null, clock);
        } catch (IllegalArgumentException e) {
            throw bad(e.getMessage());
        }
        var reach = access.scope(customerId, projectId);
        return new Scope(period.from(), period.to(), reach.customerId(), reach.projectId());
    }

    public Overview overview(Scope scope) {
        RunTotalsAndTimes runs = repository.runs(scope);
        return new Overview(scope, clock.instant(), runs.totals(), runs.times(), repository.attempts(scope),
                repository.items(scope));
    }

    public Throughput throughput(Scope scope, Bucket bucket) {
        if (bucket.points(scope) > Bucket.MAX_POINTS) {
            throw bad("The period has more than " + Bucket.MAX_POINTS + " " + bucket.sqlUnit()
                    + " buckets; use a shorter period or a wider bucket");
        }
        return new Throughput(scope, bucket, repository.throughput(scope, bucket));
    }

    /** Projects nested under their customers, in the repository's order (by name). */
    public Tenants tenants(Scope scope) {
        Map<UUID, List<TenantRow>> byCustomer = new LinkedHashMap<>();
        for (TenantRow row : repository.tenants(scope)) {
            byCustomer.computeIfAbsent(row.customerId(), id -> new ArrayList<>()).add(row);
        }
        List<CustomerRollup> customers = new ArrayList<>();
        byCustomer.forEach((customerId, rows) -> {
            ProjectCounts totals = ProjectCounts.ZERO;
            List<ProjectRollup> projects = new ArrayList<>();
            for (TenantRow row : rows) {
                totals = totals.plus(row.counts());
                projects.add(new ProjectRollup(row.projectId(), row.project(), row.counts()));
            }
            customers.add(new CustomerRollup(customerId, rows.getFirst().customer(), totals, projects));
        });
        return new Tenants(scope, customers);
    }

    /**
     * Steps with their share of all attempt time and their model items. Items are matched to the
     * steps that had attempts in the period; an item written in the period by an attempt that
     * started before it is counted in /models but not here.
     */
    public Steps steps(Scope scope) {
        List<StepMetrics> rows = repository.steps(scope);
        long total = rows.stream().mapToLong(StepMetrics::attemptSeconds).sum();
        Map<Step, StepItems> items = itemsByStep(repository.models(scope));
        List<StepMetrics> steps = rows.stream()
                .map(s -> s.withShare(total).withItems(items.get(s.step())))
                .toList();
        return new Steps(scope, total, steps);
    }

    public Failures failures(Scope scope, @Nullable FailureSource source, @Nullable Step step,
                             boolean infrastructure, int limit) {
        checkLimit(limit);
        RankedFailures ranked = repository.failures(scope, source, step, infrastructure, limit);
        return new Failures(scope, ranked.occurrences(), ranked.groups());
    }

    public SlowRuns slowest(Scope scope, @Nullable RunOutcome outcome, SlowSort sort, int limit) {
        checkLimit(limit);
        return new SlowRuns(scope, sort, outcome, repository.slowest(scope, outcome, sort, limit));
    }

    public Models models(Scope scope) {
        return new Models(scope, repository.models(scope));
    }

    public Coverage coverage(Scope scope) {
        return new Coverage(scope, repository.coverage(scope));
    }

    public ModelFailures modelFailures(Scope scope, @Nullable Step step, int limit) {
        checkLimit(limit);
        RankedModelFailures ranked = repository.modelFailures(scope, step, limit);
        return new ModelFailures(scope, ranked.calls(), ranked.groups());
    }

    // ---------------------------------------------------------------- helpers

    /** Model use summed per step, every kind and model together. */
    static Map<Step, StepItems> itemsByStep(List<ModelUse> uses) {
        // An EnumMap iterates in pipeline order, as the TreeMap of ids did.
        Map<Step, StepItems> byStep = new EnumMap<>(Step.class);
        for (ModelUse u : uses) {
            byStep.merge(u.step(), new StepItems(u.items(), u.modelCalls(), u.failed(), u.modelSeconds()),
                    StepItems::plus);
        }
        return byStep;
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw bad("limit must be between 1 and " + MAX_LIMIT);
        }
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
