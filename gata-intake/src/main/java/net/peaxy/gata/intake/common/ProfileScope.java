package net.peaxy.gata.intake.common;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Who a stored profile belongs to, for extraction and question profiles alike. One enum for both,
 * because both kinds of profile are shared or owned the same way, and the UI shows the scope the same
 * way for each.
 */
@Catalogued(name = "profileScope", description = "Who a stored extraction or question profile belongs to.")
public enum ProfileScope implements CodedValue {

    BUILTIN("Built-in",
            "Ships with GATA and is visible to every customer."),
    CUSTOMER("Customer",
            "Saved by a customer and offered only to that customer's projects.");

    private final String label;
    private final String description;

    ProfileScope(String label, String description) {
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

    /** The scope of a stored row: built-in, or owned by a customer. */
    public static ProfileScope of(boolean builtin) {
        return builtin ? BUILTIN : CUSTOMER;
    }
}
