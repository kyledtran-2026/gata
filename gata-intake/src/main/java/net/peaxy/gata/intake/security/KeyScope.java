package net.peaxy.gata.intake.security;

/**
 * What a stored key reaches: every project of its customer, or one project. Platform keys are not a
 * scope of a stored key: they exist only in configuration.
 */
public enum KeyScope {

    CUSTOMER,
    PROJECT;

    /** A wider scope reaches everything a narrower one does: CUSTOMER covers PROJECT. */
    public boolean covers(KeyScope other) {
        return this == CUSTOMER || other == PROJECT;
    }
}
