package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.Level;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The operation acts on one resource named by a path variable. Before the handler runs, the
 * resource's owner is resolved and the caller is checked against it by {@link AccessPolicy}.
 *
 * <pre>{@code
 * @Access(type = ResourceType.RUN, param = "runId", level = Level.WRITE)
 * @PostMapping("/runs/{runId}/retrigger")
 * }</pre>
 *
 * Every admin API handler carries exactly one of {@code @Access}, {@link PlatformOnly} or
 * {@link Unscoped}; AccessRegistryTest fails the build otherwise.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Access {

    ResourceType type();

    /** Name of the path variable that holds the resource's id. */
    String param();

    Level level();

    /** {@code CUSTOMER_KEY} for operations a project key may never perform (decision D4). */
    AccessPolicy.Holder holder() default AccessPolicy.Holder.ANY_KEY;

    /**
     * Whether a WRITE operation is open while the resource's customer or project is disabled. False
     * refuses it with 409. True only for operations that enable, stop or withdraw something, which
     * must not wait for the owner to be enabled first. READ operations are always open.
     */
    boolean whileDisabled() default false;
}
