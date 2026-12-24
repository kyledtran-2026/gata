package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Whether a customer or project can be used. Derived from the disabled_at of both, never stored. */
@Catalogued(name = "tenantState", description = "Whether a customer or project can be used.")
public enum TenantState implements CodedValue {

    ENABLED("Enabled",
            "Its keys work and its data can be changed."),
    DISABLED("Disabled",
            "Disabled itself: its keys are refused and nothing below it can be changed until it is enabled."),
    /** Only for a project. Enabling the customer returns it to ENABLED. */
    CUSTOMER_DISABLED("Customer disabled",
            "The project is enabled, but its customer is disabled.");

    private final String label;
    private final String description;

    TenantState(String label, String description) {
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
}
