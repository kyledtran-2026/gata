package net.peaxy.gata.intake.source;

/** What a sync found and did, as stored in gata_source_syncs. */
public record SyncCounts(int listed, int newDocuments, int newVersions, int unchanged, int tokenOnly, int restored,
                         int retired, int retireBlocked, int skipped, int unsupported, int failed) {

    public static final SyncCounts NONE = new SyncCounts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
}
