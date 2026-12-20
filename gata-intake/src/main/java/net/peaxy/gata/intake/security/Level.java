package net.peaxy.gata.intake.security;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What a key may do: read, or read and write. Each endpoint declares the level it needs; the HTTP
 * method does not decide it, because search and evaluate are POST and only read.
 */
@Catalogued(name = "accessLevel", description = "What an API key may do.", columns = "gata_api_keys.access_level")
public enum Level implements CodedValue {

    READ("Read",
            "Read data and run searches and evaluations."),
    WRITE("Read and write",
            "Everything READ allows, and change data.");

    private final String label;
    private final String description;

    Level(String label, String description) {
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

    /** Whether a key with this level may perform an operation that needs {@code needed}. */
    public boolean covers(Level needed) {
        return this == WRITE || needed == READ;
    }
}
