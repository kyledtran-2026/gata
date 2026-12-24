package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Whether a stored key works now. Derived from revoked_at, expires_at and whether its customer or
 * project is disabled; never stored.
 */
@Catalogued(name = "keyState", description = "Whether a stored API key works now.")
public enum KeyState implements CodedValue {

    /** Not revoked, not expired, and its owners are enabled: it authenticates (from an allowed address). */
    ACTIVE("Active",
            "Not revoked, not expired, and its customer and project are enabled: it authenticates from an allowed address."),
    /** It would work, but its customer or project is disabled; it works again when that is enabled. */
    DISABLED("Disabled",
            "Its customer or project is disabled; it works again when that is enabled."),
    /** Past expires_at and never revoked. */
    EXPIRED("Expired",
            "Past its expiry and never revoked."),
    /** Revoked, whether or not it has also expired. */
    REVOKED("Revoked",
            "Revoked, whether or not it has also expired.");

    private final String label;
    private final String description;

    KeyState(String label, String description) {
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
