package net.peaxy.gata.intake.security.keys;

/** Why a key was revoked: gata_api_keys.revoke_reason. */
public enum RevokeReason {

    /** The key leaked or may have; its events show whether it was tried afterwards. */
    COMPROMISED,
    /** Its replacement (replacesKeyId) is in use. */
    ROTATED,
    /** The tool or person it was for no longer needs it. */
    NOT_NEEDED
}
