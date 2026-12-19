package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.core.util.Durations;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.worker.ServiceStatusRepository.PausedService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pauses a service a step found down, probes paused services, and resumes them when they answer.
 *
 * <p>While a service is paused, the worker claims none of its steps ({@link #blockedSteps}), and
 * the runs that found it down wait until its next probe without using attempts. Steps of other
 * services go on: MinerU keeps parsing while the model server is down, and the model steps keep
 * working through parsed documents while MinerU is down. When a probe gets an answer, the service
 * is resumed and its waiting runs are claimable at once.
 *
 * <p>Probes back off: {@code probe-interval} after the pause, then twice as long after each failed
 * probe, up to {@code probe-max-interval}.
 */
@Component
public class ServiceMonitor {

    private static final Logger LOG = LoggerFactory.getLogger(ServiceMonitor.class);

    private final ServiceStatusRepository status;
    private final ServiceProbes probes;
    private final WorkerProperties.Services settings;

    public ServiceMonitor(ServiceStatusRepository status, ServiceProbes probes, WorkerProperties props) {
        this.status = status;
        this.probes = probes;
        this.settings = props.services();
    }

    /** Steps the worker must not claim now: those of every paused service. */
    public Set<Integer> blockedSteps() {
        Set<Integer> steps = new TreeSet<>();
        status.paused().forEach(s -> steps.addAll(s.steps()));
        return steps;
    }

    /**
     * Pauses {@code service} and every service on the same server.
     *
     * @return how long the run that found it down should wait: until the service's next probe
     */
    public Duration pause(ModelService service, String error) {
        Instant next = null;
        for (ModelService s : probes.sameServer(service)) {
            ServiceStatusRepository.Pause pause = status.pause(s, error, settings.probeInterval());
            if (pause.started()) {
                LOG.warn("{} paused: no step that needs it (steps {}) runs until it answers again; probing in {}. {}",
                        s, new TreeSet<>(s.steps()), Durations.human(settings.probeInterval()), error);
            }
            if (next == null || pause.nextProbeAt().isBefore(next)) {
                next = pause.nextProbeAt();
            }
        }
        Duration wait = Duration.between(Instant.now(), next);
        return wait.isNegative() ? Duration.ZERO : wait;
    }

    /** Probes every paused service whose probe is due; called by each poll before claiming. */
    public void probeDue() {
        for (PausedService paused : status.claimDue(settings.probeInterval())) {
            Optional<String> down = probes.probe(paused.service());
            if (down.isEmpty()) {
                status.resume(paused.service()).ifPresent(d -> LOG.info("{} answers again after {} paused; its steps {} go on",
                        paused.service(), Durations.human(d), new TreeSet<>(paused.service().steps())));
            } else {
                Duration wait = backoff(settings.probeInterval(), settings.probeMaxInterval(), paused.probeFailures() + 1);
                status.probeFailed(paused.service(), down.get(), wait);
                LOG.debug("{} still not answering after {} probes; next probe in {}: {}", paused.service(),
                        paused.probeFailures() + 1, Durations.human(wait), down.get());
            }
        }
    }

    /** The wait after {@code failures} failed probes: the interval doubled for each, at most {@code max}. */
    static Duration backoff(Duration interval, Duration max, int failures) {
        Duration wait = interval.multipliedBy(1L << Math.min(Math.max(failures, 0), 20));
        return wait.compareTo(max) > 0 ? max : wait;
    }
}
