package net.peaxy.gata.intake.source;

/** gata_source_syncs.status. */
public enum SyncStatus {
    RUNNING,
    /** Finished; every change it found was applied. */
    DONE,
    /** Finished, but the retirements it found exceeded the limit and were not applied. */
    BLOCKED,
    /** The listing or the sync failed; nothing was retired. */
    FAILED
}
