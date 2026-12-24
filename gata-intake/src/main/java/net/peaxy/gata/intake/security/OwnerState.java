package net.peaxy.gata.intake.security;

/**
 * Whether the owners of a key (its customer, and its project for a project key) let it be used.
 * Read with the key on every request, so a change of the owner applies to the key's next request
 * without a write to the key.
 */
public enum OwnerState {

    /** The customer, and the project of a project key, exist and are enabled. */
    LIVE,
    /** The customer or the project is disabled; the key works again when it is enabled. */
    DISABLED,
    /** The customer or the project is soft deleted. */
    DELETED
}
