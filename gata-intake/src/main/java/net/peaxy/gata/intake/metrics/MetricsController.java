package net.peaxy.gata.intake.metrics;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.metrics.Metrics.Bucket;
import net.peaxy.gata.intake.metrics.Metrics.Coverage;
import net.peaxy.gata.intake.metrics.Metrics.FailureSource;
import net.peaxy.gata.intake.metrics.Metrics.Failures;
import net.peaxy.gata.intake.metrics.Metrics.ModelFailures;
import net.peaxy.gata.intake.metrics.Metrics.Models;
import net.peaxy.gata.intake.metrics.Metrics.Overview;
import net.peaxy.gata.intake.metrics.Metrics.RunOutcome;
import net.peaxy.gata.intake.metrics.Metrics.Scope;
import net.peaxy.gata.intake.metrics.Metrics.SlowRuns;
import net.peaxy.gata.intake.metrics.Metrics.SlowSort;
import net.peaxy.gata.intake.metrics.Metrics.Steps;
import net.peaxy.gata.intake.metrics.Metrics.Tenants;
import net.peaxy.gata.intake.metrics.Metrics.Throughput;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Unscoped;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/**
 * Ingestion metrics over a period: how much went through, where the time goes, and what fails.
 * The live view of runs in flight stays in {@code /api/v1/pipeline} (summary, active); these
 * endpoints are for trends and for deciding what to improve.
 *
 * <pre>
 * GET /api/v1/metrics/overview?from=&amp;to=&amp;customerId=&amp;projectId=
 * GET /api/v1/metrics/throughput?bucket=DAY&amp;...
 * GET /api/v1/metrics/tenants?...
 * GET /api/v1/metrics/steps?...
 * GET /api/v1/metrics/failures?source=&amp;step=&amp;infrastructure=false&amp;limit=10&amp;...
 * GET /api/v1/metrics/slowest?sort=WALL_CLOCK&amp;outcome=&amp;limit=10&amp;...
 * GET /api/v1/metrics/models?...
 * </pre>
 *
 * <p>Every endpoint takes the same scope: {@code from} (inclusive) and {@code to} (exclusive) as
 * ISO-8601 instants, default the last 7 days, at most 400 days; and optionally {@code customerId}
 * or {@code projectId}. 400 for a bad period, bucket count, enum value, or limit.
 *
 * <p>Each call is one to three aggregate reads of the fact views, cheap enough to refresh a page
 * every minute; it is not meant for polling every few seconds as the pipeline endpoints are.
 *
 * <p>Every endpoint is {@link Unscoped}: {@code MetricsService.scope} narrows the requested
 * {@code customerId} and {@code projectId} to the caller's reach with AccessGuard, so a customer key
 * sees its customer and a project key its project whatever it asks for.
 */
@RestController
@RequestMapping("/api/v1/metrics")
public class MetricsController {

    private static final String SCOPED = "MetricsService.scope narrows customerId and projectId with AccessGuard.scope";

    private final MetricsService service;

    public MetricsController(MetricsService service) {
        this.service = service;
    }

    /**
     * The scope parameters every endpoint shares, bound from the query string by Spring's
     * constructor binding. A record rather than four parameters on each method, so the scope is
     * declared once and cannot drift between endpoints.
     */
    public record ScopeParams(@Nullable Instant from, @Nullable Instant to, @Nullable UUID customerId,
                              @Nullable UUID projectId) {
    }

    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/overview")
    public Overview overview(ScopeParams params) {
        return service.overview(scope(params));
    }

    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/throughput")
    public Throughput throughput(ScopeParams params, @RequestParam(defaultValue = "DAY") Bucket bucket) {
        return service.throughput(scope(params), bucket);
    }

    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/tenants")
    public Tenants tenants(ScopeParams params) {
        return service.tenants(scope(params));
    }

    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/steps")
    public Steps steps(ScopeParams params) {
        return service.steps(scope(params));
    }

    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/failures")
    public Failures failures(ScopeParams params,
                             @RequestParam(required = false) @Nullable FailureSource source,
                             @RequestParam(required = false) @Nullable Step step,
                             @RequestParam(defaultValue = "false") boolean infrastructure,
                             @RequestParam(defaultValue = "10") int limit) {
        return service.failures(scope(params), source, step, infrastructure, limit);
    }

    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/slowest")
    public SlowRuns slowest(ScopeParams params,
                            @RequestParam(required = false) @Nullable RunOutcome outcome,
                            @RequestParam(defaultValue = "WALL_CLOCK") SlowSort sort,
                            @RequestParam(defaultValue = "10") int limit) {
        return service.slowest(scope(params), outcome, sort, limit);
    }

    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/models")
    public Models models(ScopeParams params) {
        return service.models(scope(params));
    }

    /** Step results of the runs created in the period: status counts and coverage per step. */
    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/coverage")
    public Coverage coverage(ScopeParams params) {
        return service.coverage(scope(params));
    }

    /** Failed model calls written in the period, by step, kind and model; {@code step} narrows to one step. */
    @Unscoped(level = Level.READ, reason = SCOPED)
    @GetMapping("/model-failures")
    public ModelFailures modelFailures(ScopeParams params,
                                       @RequestParam(required = false) @Nullable Step step,
                                       @RequestParam(defaultValue = "20") int limit) {
        return service.modelFailures(scope(params), step, limit);
    }

    private Scope scope(ScopeParams p) {
        return service.scope(p.from(), p.to(), p.customerId(), p.projectId());
    }
}
