package net.peaxy.gata.intake.source;

/** gata_source_syncs.trigger. */
public enum SyncTrigger {
    /** The source's interval. */
    SCHEDULE,
    /** POST /sources/{id}/sync. */
    API
}
