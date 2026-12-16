package net.peaxy.gata.intake.security;

/** The kinds of rows in gata_api_key_events. */
public enum KeyEvent {

    CREATED(false),
    UPDATED(false),
    REVOKED(false),
    REFUSED_REVOKED(true),
    REFUSED_EXPIRED(true),
    REFUSED_ADDRESS(true),
    PLATFORM_USED(true);

    private final boolean throttled;

    KeyEvent(boolean throttled) {
        this.throttled = throttled;
    }

    /**
     * Authentication events are written at most once per key per event resolution, so a client
     * retrying with a revoked key, or a script using the platform key in a loop, cannot flood the
     * table. Administrative events are always written.
     */
    public boolean throttled() {
        return throttled;
    }
}
