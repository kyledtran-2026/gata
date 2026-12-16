package net.peaxy.gata.chat.onprem.access;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Who may call an endpoint. Every handler method of GATA-CHAT carries one; AccessRuleTest fails the
 * build otherwise, and {@link AccessInterceptor} refuses a handler without one at runtime.
 *
 * <p>Declared per method, never on the class, so a method added to a controller does not silently
 * take over a rule that was chosen for another one.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Access {

    Audience value();

    /** Why the audience is right. Required for {@link Audience#PUBLIC}; shown in the API description. */
    String reason() default "";

    enum Audience {
        /** Anyone who can reach the port, without identifying themselves. */
        PUBLIC,
        /** An identified user; the handler limits the work to the projects granted to them. */
        USER,
        /** An identified administrator of this install. */
        ADMIN
    }
}
