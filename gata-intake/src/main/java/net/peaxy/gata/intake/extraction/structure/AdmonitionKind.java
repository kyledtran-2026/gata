package net.peaxy.gata.intake.extraction.structure;

import java.util.Locale;

/**
 * Safety and advisory labels. Military manuals use DANGER, WARNING, CAUTION, and NOTE; vendor
 * manuals add IMPORTANT, ATTENTION, and TIP. They are kept apart from headings because they never
 * start a new topic: they qualify the step that follows them.
 */
public enum AdmonitionKind {
    DANGER,
    WARNING,
    CAUTION,
    NOTE,
    IMPORTANT,
    ATTENTION,
    TIP;

    /** The kind for a label word in any case; "Notes" is NOTE. */
    static AdmonitionKind fromLabel(String label) {
        String upper = label.toUpperCase(Locale.ROOT);
        return valueOf(upper.equals("NOTES") ? "NOTE" : upper);
    }
}
