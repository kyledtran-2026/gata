package net.peaxy.gata.core.release;

/**
 * Who may load a release. Each GATA-CHAT install lists the channels it accepts, so a production
 * site cannot load a release built for testing by mistake.
 */
public enum Channel {
    /** Internal testing; may be incomplete. */
    QA,
    /** Customer or field validation; may be incomplete. */
    VALIDATION,
    /** Production use; always complete. */
    PRODUCTION;

    /** Whether a release that leaves out documents may be built for this channel. */
    public boolean allowsIncomplete() {
        return this != PRODUCTION;
    }
}
