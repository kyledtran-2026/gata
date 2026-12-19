package net.peaxy.gata.core.catalog;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Puts an enum in the enum catalog ({@code GET /api/v1/enums}) under a name, and ties it to the
 * columns that store its codes.
 *
 * <p>The enum must implement {@link CodedValue}; the catalog refuses it at startup otherwise. An
 * annotation rather than a registry list, so an enum and its entry in the catalog are declared in
 * one place and a new coded value cannot be added without a decision about where it is stored.
 *
 * <pre>{@code
 * @Catalogued(name = "stepStatus", description = "Where a run stands on its current step.",
 *             columns = "gata_ingestion_runs.step_status")
 * public enum StepStatus implements CodedValue { ... }
 * }</pre>
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface Catalogued {

    /** Catalog name in lower camel case ({@code stepStatus}), unique across the catalog: what the UI looks values up by. */
    String name();

    /** What the values say, in one sentence. */
    String description();

    /**
     * Columns that store the codes, as {@code table.column}. At startup each one's {@code CHECK}
     * list must hold exactly the enum's codes. Empty for values only the API carries.
     */
    String[] columns() default {};
}
