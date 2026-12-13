package net.peaxy.gata.intake.mineru;

import java.net.URI;
import java.util.Map;

/**
 * Number of MinerU tasks GATA currently has open on each base URL, across all GATA instances.
 * Implemented with a query on gata_ingestion_runs, so the count survives restarts.
 */
@FunctionalInterface
public interface MineruLoad {
    Map<URI, Long> openTasksByBaseUrl();
}
