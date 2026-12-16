package net.peaxy.gata.intake.security.keys;

/** Whether a stored key works now. Derived from revoked_at and expires_at, never stored. */
public enum KeyState {

    /** Not revoked and not expired: it authenticates (from an allowed address). */
    ACTIVE,
    /** Past expires_at and never revoked. */
    EXPIRED,
    /** Revoked, whether or not it has also expired. */
    REVOKED
}
