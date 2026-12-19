package net.peaxy.gata.intake.metrics;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.metrics.Metrics.Bucket;
import net.peaxy.gata.intake.metrics.Metrics.ModelFailureGroup;
import net.peaxy.gata.intake.metrics.Metrics.ModelFailures;
import net.peaxy.gata.intake.metrics.Metrics.ModelUse;
import net.peaxy.gata.intake.metrics.Metrics.ProjectCounts;
import net.peaxy.gata.intake.metrics.Metrics.Scope;
import net.peaxy.gata.intake.metrics.Metrics.StepMetrics;
import net.peaxy.gata.intake.metrics.Metrics.Steps;
import net.peaxy.gata.intake.metrics.Metrics.Tenants;
import net.peaxy.gata.intake.metrics.MetricsRepository.RankedModelFailures;
import net.peaxy.gata.intake.metrics.MetricsRepository.TenantRow;
import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.CurrentCaller;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessException;
import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.access.Owner;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The service's own logic: scope rules, limits, shares, nesting. The SQL is checked against Postgres. */
class MetricsServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");
    private static final UUID ACME = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID BETA = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
    private static final UUID MANUALS = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    private ApiPrincipal caller = new ApiPrincipal.Platform("config[0]");
    private final MetricsRepository repository = mock(MetricsRepository.class);
    private final MetricsService service = new MetricsService(repository, guard(), Clock.fixed(NOW, ZoneOffset.UTC));

    // ---------------------------------------------------------------- scope

    @Test
    void aMissingPeriodIsTheWeekBeforeNow() {
        Scope scope = service.scope(null, null, null, null);

        assertThat(scope.to()).isEqualTo(NOW);
        assertThat(scope.from()).isEqualTo(NOW.minus(Duration.ofDays(7)));
    }

    @Test
    void aMissingFromIsAWeekBeforeTheGivenTo() {
        Instant to = Instant.parse("2026-11-01T00:00:00Z");

        assertThat(service.scope(null, to, null, null).from()).isEqualTo(Instant.parse("2026-10-25T00:00:00Z"));
    }

    @Test
    void aReversedOrEmptyPeriodIsABadRequest() {
        assertThatThrownBy(() -> service.scope(NOW, NOW.minusSeconds(1), null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("from must be before to");
        assertThatThrownBy(() -> service.scope(NOW, NOW, null, null))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void aPeriodLongerThan400DaysIsABadRequest() {
        assertThat(service.scope(NOW.minus(Duration.ofDays(400)), NOW, null, null)).isNotNull();
        assertThatThrownBy(() -> service.scope(NOW.minus(Duration.ofDays(401)), NOW, null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400 days");
    }

    @Test
    void aPlatformKeyGetsTheTenantFiltersItAskedFor() {
        assertThat(service.scope(null, null, BETA, null).customerId()).isEqualTo(BETA);
        Scope project = service.scope(null, null, null, MANUALS);
        assertThat(project.customerId()).isNull();
        assertThat(project.projectId()).isEqualTo(MANUALS);
    }

    @Test
    void aCustomerKeyIsHeldToItsCustomerWhateverItAsks() {
        caller = new ApiPrincipal.Customer(UUID.randomUUID(), ACME, Level.READ, NOW.plus(Duration.ofDays(1)));

        Scope everything = service.scope(null, null, null, null);
        assertThat(everything.customerId()).isEqualTo(ACME);
        assertThat(everything.projectId()).isNull();
        assertThatThrownBy(() -> service.scope(null, null, BETA, null)).isInstanceOf(AccessException.NotFound.class);
    }

    @Test
    void aProjectKeyIsHeldToItsProject() {
        caller = new ApiPrincipal.Project(UUID.randomUUID(), ACME, MANUALS, Level.READ, NOW.plus(Duration.ofDays(1)));

        Scope scope = service.scope(null, null, null, null);
        assertThat(scope.customerId()).isEqualTo(ACME);
        assertThat(scope.projectId()).isEqualTo(MANUALS);
    }

    @Test
    void aBadPeriodIsABadRequestBeforeAnyTenantCheck() {
        caller = new ApiPrincipal.Customer(UUID.randomUUID(), ACME, Level.READ, NOW.plus(Duration.ofDays(1)));

        assertThatThrownBy(() -> service.scope(NOW, NOW, BETA, null)).isInstanceOf(ResponseStatusException.class);
    }

    // ---------------------------------------------------------------- throughput

    @Test
    void hourlyBucketsOverAYearAreRefusedBeforeAnyQuery() {
        Scope year = service.scope(NOW.minus(Duration.ofDays(365)), NOW, null, null);

        assertThatThrownBy(() -> service.throughput(year, Bucket.HOUR))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("wider bucket");
        verifyNoInteractions(repository);
    }

    @Test
    void dailyBucketsOverAYearAreAllowed() {
        Scope year = service.scope(NOW.minus(Duration.ofDays(365)), NOW, null, null);
        when(repository.throughput(year, Bucket.DAY)).thenReturn(List.of());

        assertThat(service.throughput(year, Bucket.DAY).bucket()).isEqualTo(Bucket.DAY);
        assertThat(Bucket.DAY.points(year)).isLessThanOrEqualTo(Bucket.MAX_POINTS);
    }

    // ---------------------------------------------------------------- steps

    @Test
    void stepsGetTheirShareOfAllAttemptTimeAndTheirModelItems() {
        Scope scope = service.scope(null, null, null, null);
        when(repository.steps(scope)).thenReturn(List.of(step(Step.PARSE_MINERU, 300),
                step(Step.DESCRIBE_IMAGES, 600), step(Step.EMBED, 100)));
        when(repository.models(scope)).thenReturn(List.of(
                new ModelUse(Step.DESCRIBE_IMAGES, "IMAGE", "gemma", 10, 8, 2, 400, 20_000L, 45_000L, null),
                new ModelUse(Step.DESCRIBE_IMAGES, "IMAGE", null, 3, 0, 0, 0, null, null, null)));

        Steps steps = service.steps(scope);

        assertThat(steps.attemptSeconds()).isEqualTo(1_000);
        assertThat(steps.steps()).extracting(StepMetrics::sharePercent)
                .containsExactly(new BigDecimal("30.0"), new BigDecimal("60.0"), new BigDecimal("10.0"));
        StepMetrics images = steps.steps().get(1);
        assertThat(images.items()).isNotNull();
        assertThat(images.items().items()).isEqualTo(13);
        assertThat(images.items().modelCalls()).isEqualTo(8);
        assertThat(images.items().failed()).isEqualTo(2);
        assertThat(steps.steps().getFirst().items()).isNull();
    }

    @Test
    void noAttemptsGiveZeroSharesRatherThanAnError() {
        Scope scope = service.scope(null, null, null, null);
        when(repository.steps(scope)).thenReturn(List.of(step(Step.PARSE_MINERU, 0)));
        when(repository.models(scope)).thenReturn(List.of());

        assertThat(service.steps(scope).steps().getFirst().sharePercent()).isEqualByComparingTo("0");
    }

    // ---------------------------------------------------------------- tenants

    @Test
    void projectsAreNestedUnderTheirCustomerWithTotals() {
        Scope scope = service.scope(null, null, null, null);
        Instant early = NOW.minus(Duration.ofDays(2));
        when(repository.tenants(scope)).thenReturn(List.of(
                row(ACME, "Acme", "Manuals", counts(10, 4, early)),
                row(ACME, "Acme", "Specs", counts(5, 2, NOW)),
                row(BETA, "Beta", "Empty", ProjectCounts.ZERO)));

        Tenants tenants = service.tenants(scope);

        assertThat(tenants.customers()).hasSize(2);
        var acme = tenants.customers().getFirst();
        assertThat(acme.projects()).hasSize(2);
        assertThat(acme.totals().documents()).isEqualTo(15);
        assertThat(acme.totals().runsStarted()).isEqualTo(6);
        assertThat(acme.totals().lastRunAt()).isEqualTo(NOW);
        assertThat(tenants.customers().get(1).totals().lastRunAt()).isNull();
    }

    // ---------------------------------------------------------------- limits

    @Test
    void aLimitOutsideOneToAHundredIsABadRequest() {
        Scope scope = service.scope(null, null, null, null);

        assertThatThrownBy(() -> service.failures(scope, null, null, false, 0))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.slowest(scope, null, Metrics.SlowSort.WALL_CLOCK, 101))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void percentagesRoundToOneDecimalAndNullMeansNoData() {
        assertThat(Metrics.percent(1, 3)).isEqualByComparingTo("33.3");
        assertThat(Metrics.percent(2, 3)).isEqualByComparingTo("66.7");
        assertThat(Metrics.percentOrNull(0, 0)).isNull();
    }

    // ---------------------------------------------------------------- fixtures

    /** Two customers and one project; the caller is whatever the test set last. */
    private AccessGuard guard() {
        CurrentCaller current = new CurrentCaller() {
            @Override
            public ApiPrincipal get() {
                return caller;
            }
        };
        return new AccessGuard(current, (type, id) -> {
            if (type == ResourceType.CUSTOMER && (id.equals(ACME) || id.equals(BETA))) {
                return Optional.of(new Owner.OfCustomer(id));
            }
            if (type == ResourceType.PROJECT && id.equals(MANUALS)) {
                return Optional.of(new Owner.OfProject(ACME, MANUALS));
            }
            return Optional.empty();
        });
    }

    // ---------------------------------------------------------------- model failures

    @Test
    void modelFailuresRefuseALimitOutOfRangeBeforeAnyQuery() {
        Scope scope = service.scope(null, null, null, null);

        assertThatThrownBy(() -> service.modelFailures(scope, null, 0)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.modelFailures(scope, null, MetricsService.MAX_LIMIT + 1))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void modelFailuresCarryTheCallsTheyWereRankedFrom() {
        Scope scope = service.scope(null, null, null, null);
        ModelFailureGroup cutOff = new ModelFailureGroup(Step.QUESTIONS, "TRUNCATED", "qwen3-14b", 6,
                new BigDecimal("75.0"), 3, 2, 2, 41_000L, NOW, NOW);
        when(repository.modelFailures(scope, Step.QUESTIONS, 20)).thenReturn(new RankedModelFailures(8, List.of(cutOff)));

        ModelFailures failures = service.modelFailures(scope, Step.QUESTIONS, 20);

        assertThat(failures.calls()).isEqualTo(8);
        assertThat(failures.groups()).containsExactly(cutOff);
    }

    private static StepMetrics step(Step step, long seconds) {
        return new StepMetrics(step, 1, 1, 1, 0, 0, 0, 0, 0, 0, seconds, BigDecimal.ZERO, null, null,
                null, null, null);
    }

    private static ProjectCounts counts(int documents, int runs, Instant last) {
        return new ProjectCounts(documents, documents, runs, runs, 0, 0, 0, 0, 0, 0, last);
    }

    private static TenantRow row(UUID customerId, String customer, String project, ProjectCounts counts) {
        return new TenantRow(customerId, customer, UUID.nameUUIDFromBytes(project.getBytes()), project, counts);
    }
}
