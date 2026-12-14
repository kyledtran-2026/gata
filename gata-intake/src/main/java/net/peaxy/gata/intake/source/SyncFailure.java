package net.peaxy.gata.intake.source;

/** One item a sync could not fetch or store, as recorded in gata_source_syncs.failures. */
public record SyncFailure(String externalId, String title, String reason) {
}
