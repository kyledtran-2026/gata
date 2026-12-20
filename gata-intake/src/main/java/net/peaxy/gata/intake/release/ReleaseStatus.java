package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Where a release stands (gata_releases.status). GATA-IN's own: the package format has no status,
 * because GATA-CHAT only ever sees published releases.
 *
 * <p>BUILDING ends in BUILT or FAILED; a BUILT release is published or retired, and a PUBLISHED one
 * retired. A RETIRED release keeps its record but no longer pins its runs.
 */
@Catalogued(name = "releaseStatus", description = "Where a release stands, from its build to its withdrawal.",
        columns = "gata_releases.status")
public enum ReleaseStatus implements CodedValue {

    BUILDING("Building",
            "The package is being written."),
    BUILT("Built",
            "The package is stored and not yet offered to GATA-CHAT."),
    PUBLISHED("Published",
            "Listed and downloadable through the sync API."),
    RETIRED("Retired",
            "Withdrawn: no longer listed, and its runs are no longer pinned."),
    FAILED("Failed",
            "The build failed; see its error. No package is kept.");

    private final String label;
    private final String description;

    ReleaseStatus(String label, String description) {
        this.label = label;
        this.description = description;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String description() {
        return description;
    }
}
