package net.peaxy.gata.intake.source;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Source and sync settings ({@code gata.sources.*}).
 *
 * @param schedulerEnabled    start syncs on their sources' intervals; API syncs work either way
 * @param pollInterval        how often the scheduler looks for due sources
 * @param leaseDuration       how long a sync's claim on its source lasts without a heartbeat
 * @param maxConcurrentSyncs  syncs this instance runs at once, scheduled and API together
 * @param fetchConcurrency    items one sync fetches and stores at once
 * @param maxRetireShare      share of a source's active documents one sync may retire without
 *                            allowRetire=all; more makes the sync BLOCKED
 * @param retireAlwaysAllowed retirements a sync may always make, whatever the share, so deleting a
 *                            file from a small folder is not blocked; an empty listing is blocked anyway
 * @param maxRecordedFailures failed items recorded per sync; the count goes on past it
 */
@Validated
@ConfigurationProperties("gata.sources")
public record SourceProperties(
        @DefaultValue("true") boolean schedulerEnabled,
        @DefaultValue("30s") Duration pollInterval,
        @DefaultValue("5m") Duration leaseDuration,
        @DefaultValue("1m") Duration heartbeatInterval,
        @Positive @DefaultValue("2") int maxConcurrentSyncs,
        @Positive @DefaultValue("4") int fetchConcurrency,
        @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.2") double maxRetireShare,
        @PositiveOrZero @DefaultValue("2") int retireAlwaysAllowed,
        @Positive @DefaultValue("500") int maxRecordedFailures,
        @DefaultValue Inbox inbox) {

    /**
     * The bucket OBJECT_STORE sources read from, on the same object store connection as
     * {@code gata.objectstore}. It must not be GATA's own bucket: the inbox holds what customers
     * hand over, GATA's bucket what GATA manages, and each gets its own access policy and lifecycle.
     *
     * @param bucket each project's files go under {@code <customer object name>/<project object name>/}
     */
    public record Inbox(@DefaultValue("gata-inbox") String bucket) {

        public Inbox {
            bucket = bucket == null || bucket.isBlank() ? "gata-inbox" : bucket.strip();
        }
    }

    public SourceProperties {
        inbox = inbox == null ? new Inbox(null) : inbox;
        if (heartbeatInterval.multipliedBy(2).compareTo(leaseDuration) > 0) {
            throw new IllegalArgumentException("gata.sources.heartbeat-interval must be at most half of lease-duration, "
                    + "or leases expire between heartbeats");
        }
    }
}
