package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.worker.RunQueue.LaneView;
import net.peaxy.gata.intake.ingestion.worker.ServiceMonitor.Resume;
import net.peaxy.gata.intake.ingestion.worker.ServiceMonitor.ServiceState;
import net.peaxy.gata.intake.ingestion.worker.ServiceStatusRepository.Outage;
import net.peaxy.gata.intake.metrics.Metrics.Scope;
import net.peaxy.gata.intake.security.access.PlatformOnly;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The shared capacity of the pipeline: the services steps call, whether each is paused, and the
 * lanes with the runs in them and waiting for them.
 *
 * <p>Platform keys only: URLs and server errors describe the platform, and the lanes list every
 * tenant's runs. A project sees its own share in {@code GET /projects/{projectId}/ingestion}
 * ({@code lanes}, {@code pausedServices}) and a run in {@code GET /runs/{runId}} ({@code lane},
 * {@code queuePosition}, {@code waitingFor}).
 *
 * <p>{@code GET /services} and {@code GET /lanes} are single reads, cheap enough to poll every few
 * seconds; {@code POST /services/{service}/resume} sends one probe request.
 */
@RestController
@RequestMapping("/api/v1")
public class ServiceController {

    /** Most waiting runs listed per lane. */
    static final int MAX_LIMIT = 500;

    /**
     * Response of a resume.
     *
     * @param resumed services that were paused and are not now; empty when none was
     */
    public record ResumeResponse(List<ModelService> resumed, List<ServiceState> services) {
    }

    /** Response of the outage report. */
    public record Outages(Instant from, Instant to, List<Outage> services) {
    }

    private final ServiceMonitor monitor;
    private final ServiceStatusRepository status;
    private final RunQueue queue;
    private final Clock clock = Clock.systemUTC();

    public ServiceController(ServiceMonitor monitor, ServiceStatusRepository status, RunQueue queue) {
        this.monitor = monitor;
        this.status = status;
        this.queue = queue;
    }

    /** Every service with its steps and URLs, and when paused: since when, the last error, the next probe. */
    @PlatformOnly
    @GetMapping("/services")
    public List<ServiceState> services() {
        return monitor.states();
    }

    /**
     * Probes the service now and resumes it, with the services on its server, when it answers: for
     * a server known to be back, without waiting for the next probe. 200 also when it was not
     * paused; 503 with the probe's error when it does not answer, and nothing changes.
     */
    @PlatformOnly
    @PostMapping("/services/{service}/resume")
    public ResumeResponse resume(@PathVariable String service) {
        ModelService target = parse(service);
        return switch (monitor.resumeNow(target)) {
            case Resume.Up up -> new ResumeResponse(up.resumed(), monitor.states());
            case Resume.Down down -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    target + " does not answer: " + down.reason());
        };
    }

    /**
     * Time each service was paused in a period, the pause going on now included. The period follows
     * the metrics endpoints: {@code to} defaults to now, {@code from} to a week before it, at most
     * 400 days.
     */
    @PlatformOnly
    @GetMapping("/services/outages")
    public Outages outages(@RequestParam(required = false) @Nullable Instant from,
                           @RequestParam(required = false) @Nullable Instant to) {
        Scope period;
        try {
            period = Scope.of(from, to, null, null, clock);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        return new Outages(period.from(), period.to(), status.outages(period.from(), period.to()));
    }

    /** Every lane with the runs in it and the first {@code limit} runs waiting, in admission order. */
    @PlatformOnly
    @GetMapping("/lanes")
    public List<LaneView> lanes(@RequestParam(defaultValue = "20") int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_LIMIT);
        }
        return queue.lanes(limit);
    }

    /** A service name in any letter case; 404 for one that does not exist, as for any unknown resource. */
    static ModelService parse(String name) {
        try {
            return ModelService.valueOf(name.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service " + name + " not found; services are "
                    + Arrays.toString(ModelService.values()));
        }
    }
}
