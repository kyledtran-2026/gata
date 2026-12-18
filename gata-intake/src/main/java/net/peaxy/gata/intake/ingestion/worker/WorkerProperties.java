package net.peaxy.gata.intake.ingestion.worker;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * Pipeline worker settings ({@code gata.worker.*}).
 *
 * @param workerId     prefix of this instance's id; a random suffix is added at startup so two
 *                     instances on one host never share an id (which would let them renew each other's leases)
 * @param maxAttempts  attempts per step before the run is marked FAILED
 * @param retryBackoff wait before retry n is retryBackoff × n
 * @param concurrency  "default" plus step ids as keys, for example {default: 4, "200": 1}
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
        @DefaultValue Map<String, Integer> concurrency) {

    public WorkerProperties {
        concurrency = concurrency == null ? Map.of() : Map.copyOf(concurrency);
        if (heartbeatInterval.multipliedBy(2).compareTo(leaseDuration) > 0) {
            throw new IllegalArgumentException("gata.worker.heartbeat-interval must be at most half of lease-duration, "
                    + "or leases expire between heartbeats");
        }
    }

    public int defaultConcurrency() {
        return concurrency.getOrDefault("default", 4);
    }

    /** Per-step limits from the numeric keys of {@code concurrency}. */
    public Map<Integer, Integer> stepConcurrency() {
        Map<Integer, Integer> limits = new HashMap<>();
        concurrency.forEach((key, value) -> {
            if (!"default".equals(key)) {
                limits.put(Integer.parseInt(key.strip()), value);
            }
        });
        return limits;
    }
}
