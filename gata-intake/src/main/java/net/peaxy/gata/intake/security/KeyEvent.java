package net.peaxy.gata.intake.security;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** The kinds of rows in gata_api_key_events. */
@Catalogued(name = "keyEvent", description = "What happened to an API key.", columns = "gata_api_key_events.event")
public enum KeyEvent implements CodedValue {

    CREATED("Created",
            "The key was created.", false),
    UPDATED("Updated",
            "The key's title, description, contact, or address ranges changed.", false),
    REVOKED("Revoked",
            "The key was revoked.", false),
    REFUSED_REVOKED("Refused: revoked",
            "A request presented the key after it was revoked.", true),
    REFUSED_EXPIRED("Refused: expired",
            "A request presented the key after it expired.", true),
    REFUSED_ADDRESS("Refused: address",
            "A request presented the key from an address outside its allowed ranges.", true),
    REFUSED_DISABLED("Refused: disabled",
            "A request presented the key while its customer or project was disabled.", true),
    PLATFORM_USED("Platform key used",
            "A configured platform key authenticated a request.", true);

    private final String label;
    private final String description;
    private final boolean throttled;

    KeyEvent(String label, String description, boolean throttled) {
        this.label = label;
        this.description = description;
        this.throttled = throttled;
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

    /**
     * Authentication events are written at most once per key per event resolution, so a client
     * retrying with a revoked key, or a script using the platform key in a loop, cannot flood the
     * table. Administrative events are always written.
     */
    public boolean throttled() {
        return throttled;
    }
}
