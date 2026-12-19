package net.peaxy.gata.intake.ingestion.worker;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Pipeline worker settings ({@code gata.worker.*}).
 *
 * @param workerId     prefix of this instance's id; a random suffix is added at startup so two
 *                     instances on one host never share an id (which would let them renew each other's leases)
 * @param maxAttempts  attempts per step before the run is marked FAILED
 * @param retryBackoff wait before retry n is retryBackoff × n
 * @param concurrency  "default" plus steps as keys, by code with dashes for underscores or by id,
 *                     for example {default: 4, parse-mineru: 1}
 * @param lanes        steps that share one resource, by lane name, with how many runs may be in
 *                     them at once ({@link Lane}); for example {llm: {steps: [describe_images,
 *                     reread_table_pages, extract_tables, chunk, context_lines, questions],
 *                     capacity: 1}} lets one document at a time into the model steps while MinerU
 *                     parses the next. Empty: every step is claimed on its own.
 * @param services     pausing and probing a service a step found down ({@link ServiceMonitor})
 */
@Validated
@ConfigurationProperties("gata.worker")
public record WorkerProperties(
        @DefaultValue("true") boolean enabled,
        @NotBlank @DefaultValue("local") String workerId,
        @DefaultValue("2s") Duration pollInterval,
        @Positive @DefaultValue("10") int batchSize,
        @DefaultValue("2m") Duration leaseDuration,
        @DefaultValue("30s") Duration heartbeatInterval,
        @Positive @DefaultValue("3") int maxAttempts,
        @DefaultValue("30s") Duration retryBackoff,
        @DefaultValue("30s") Duration shutdownTimeout,
        @DefaultValue Map<String, Integer> concurrency,
        @Valid @DefaultValue Map<String, LaneSettings> lanes,
        @Valid @DefaultValue Services services) {

    /**
     * Service pauses.
     *
     * @param probeInterval     first probe after a pause; doubles after each failed probe
     * @param probeMaxInterval  longest wait between probes
     * @param probeTimeout      time a probe waits for an answer
     * @param maxPausesPerStep  pauses of one run's step before a further one counts as a failed
     *                          attempt: a server that answers probes but fails every request of
     *                          one document must not hold that document forever
     */
    public record Services(@DefaultValue("30s") Duration probeInterval,
                           @DefaultValue("5m") Duration probeMaxInterval,
                           @DefaultValue("10s") Duration probeTimeout,
                           @Positive @DefaultValue("10") int maxPausesPerStep) {

        public Services {
            if (probeInterval.isNegative() || probeInterval.isZero() || probeMaxInterval.compareTo(probeInterval) < 0) {
                throw new IllegalArgumentException("gata.worker.services.probe-interval must be positive and at most "
                        + "probe-max-interval");
            }
        }

        public static Services defaults() {
            return new Services(Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofSeconds(10), 10);
        }
    }

    /**
     * One lane as configured; checked into a {@link Lane} by {@link Lanes}.
     *
     * @param steps    the lane's steps, each written as a code or an id (StepConverters binds both)
     * @param capacity runs in the lane at once
     */
    public record LaneSettings(@NotEmpty List<Step> steps, @Positive @DefaultValue("1") int capacity) {

        public LaneSettings {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }
    }

    /** The constructor configuration binds to; the record has a second one for settings built in code. */
    @ConstructorBinding
    public WorkerProperties {
        concurrency = concurrency == null ? Map.of() : Map.copyOf(concurrency);
        lanes = lanes == null ? Map.of() : Map.copyOf(lanes);
        services = services == null ? Services.defaults() : services;
        if (heartbeatInterval.multipliedBy(2).compareTo(leaseDuration) > 0) {
            throw new IllegalArgumentException("gata.worker.heartbeat-interval must be at most half of lease-duration, "
                    + "or leases expire between heartbeats");
        }
    }

    /** Settings built in code (tests), without lanes and with the default service settings. */
    public WorkerProperties(boolean enabled, String workerId, Duration pollInterval, int batchSize, Duration leaseDuration,
                            Duration heartbeatInterval, int maxAttempts, Duration retryBackoff, Duration shutdownTimeout,
                            Map<String, Integer> concurrency) {
        this(enabled, workerId, pollInterval, batchSize, leaseDuration, heartbeatInterval, maxAttempts, retryBackoff,
                shutdownTimeout, concurrency, Map.of(), Services.defaults());
    }

    public int defaultConcurrency() {
        return concurrency.getOrDefault("default", 4);
    }

    /**
     * Per-step limits from the keys of {@code concurrency} other than "default": a step's code, with
     * dashes for underscores ({@code parse-mineru}), or its id. An unknown key stops startup, naming
     * the known steps.
     */
    public Map<Step, Integer> stepConcurrency() {
        Map<Step, Integer> limits = new EnumMap<>(Step.class);
        concurrency.forEach((key, value) -> {
            if (!"default".equals(key)) {
                limits.put(Step.parse(key), value);
            }
        });
        return limits;
    }
}
