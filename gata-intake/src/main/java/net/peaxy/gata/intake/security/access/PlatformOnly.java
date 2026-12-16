package net.peaxy.gata.intake.security.access;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Only configured platform keys may call the operation: deployment-wide settings, embedding spaces,
 * model test endpoints, the dev API, creating and deleting customers. Stored keys get 403.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface PlatformOnly {
}
