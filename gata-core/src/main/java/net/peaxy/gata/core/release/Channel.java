package net.peaxy.gata.core.release;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Who may load a release. Each GATA-CHAT install lists the channels it accepts, so a production
 * site cannot load a release built for testing by mistake.
 */
@Catalogued(name = "releaseChannel", description = "Which GATA-CHAT installs may load a release.",
        columns = "gata_releases.channel")
public enum Channel implements CodedValue {

    QA("QA",
            "Internal testing; the release may leave out documents."),
    VALIDATION("Validation",
            "Customer or field validation; the release may leave out documents."),
    PRODUCTION("Production",
            "Production use; the release is always complete.");

    private final String label;
    private final String description;

    Channel(String label, String description) {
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

    /** Whether a release that leaves out documents may be built for this channel. */
    public boolean allowsIncomplete() {
        return this != PRODUCTION;
    }
}
