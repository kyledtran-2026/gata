package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.Level;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The path names no single resource, so only the level is checked before the handler runs. The
 * handler scopes its work with {@link AccessGuard}: a list narrowed to the caller's customer or
 * project, project ids in a body checked one by one, an upload whose project is inside the file.
 *
 * <p>The reason is required, so each use is a decision a reviewer can read next to the code.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Unscoped {

    Level level();

    /** How the handler limits the work to the caller's reach, or why there is nothing to limit. */
    String reason();
}
