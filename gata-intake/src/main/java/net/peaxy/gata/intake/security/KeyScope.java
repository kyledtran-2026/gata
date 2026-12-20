package net.peaxy.gata.intake.security;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What a stored key reaches: every project of its customer, or one project. Platform keys are not a
 * scope of a stored key: they exist only in configuration.
 */
@Catalogued(name = "keyScope", description = "What a stored API key reaches.", columns = "gata_api_keys.scope")
public enum KeyScope implements CodedValue {

    CUSTOMER("Customer",
            "Every project of the key's customer."),
    PROJECT("Project",
            "One project of the key's customer.");

    private final String label;
    private final String description;

    KeyScope(String label, String description) {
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

    /** A wider scope reaches everything a narrower one does: CUSTOMER covers PROJECT. */
    public boolean covers(KeyScope other) {
        return this == CUSTOMER || other == PROJECT;
    }
}
