package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Why a key was revoked: gata_api_keys.revoke_reason. */
@Catalogued(name = "revokeReason", description = "Why an API key was revoked.",
        columns = "gata_api_keys.revoke_reason")
public enum RevokeReason implements CodedValue {

    /** The key leaked or may have; its events show whether it was tried afterwards. */
    COMPROMISED("Compromised",
            "The key leaked or may have; its events show whether it was tried afterwards."),
    /** Its replacement (replacesKeyId) is in use. */
    ROTATED("Rotated",
            "A replacement key is in use."),
    /** The tool or person it was for no longer needs it. */
    NOT_NEEDED("Not needed",
            "The tool or person it was for no longer needs it."),
    /** Set by deleting the key's customer or project; a revoke request cannot give it. */
    OWNER_DELETED("Owner deleted",
            "The key's customer or project was deleted.");

    private final String label;
    private final String description;

    RevokeReason(String label, String description) {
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
