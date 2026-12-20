package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

import java.util.Locale;

/**
 * Safety and advisory labels. Military manuals use DANGER, WARNING, CAUTION, and NOTE; vendor
 * manuals add IMPORTANT, ATTENTION, and TIP. They are kept apart from headings because they never
 * start a new topic: they qualify the step that follows them.
 */
@Catalogued(name = "admonitionKind", description = "Labels an extraction profile treats as admonitions.")
public enum AdmonitionKind implements CodedValue {

    DANGER("Danger",
            "A hazard that can cause death or serious injury."),
    WARNING("Warning",
            "A hazard that can cause injury."),
    CAUTION("Caution",
            "A risk of damage to equipment."),
    NOTE("Note",
            "Information that qualifies the step that follows."),
    IMPORTANT("Important",
            "Information the reader must not miss."),
    ATTENTION("Attention",
            "Information that needs the reader's attention."),
    TIP("Tip",
            "Advice that makes a step easier.");

    private final String label;
    private final String description;

    AdmonitionKind(String label, String description) {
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

    /** The kind for a label word in any case; "Notes" is NOTE. */
    static AdmonitionKind fromLabel(String label) {
        String upper = label.toUpperCase(Locale.ROOT);
        return valueOf(upper.equals("NOTES") ? "NOTE" : upper);
    }
}
