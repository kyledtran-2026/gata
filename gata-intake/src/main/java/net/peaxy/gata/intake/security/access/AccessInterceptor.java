package net.peaxy.gata.intake.security.access;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;

/**
 * Runs {@link AccessRules} before every admin API handler. Registered for {@code /api/**} except the
 * sync API, whose own filter chain decides its requests ({@link AccessWebConfig}).
 *
 * <p>An {@link AccessException} thrown here goes through the same exception resolvers as one thrown
 * by a handler, so {@link AccessExceptionHandler} answers it.
 */
final class AccessInterceptor implements HandlerInterceptor {

    private final AccessRules rules;

    AccessInterceptor(AccessRules rules) {
        this.rules = rules;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            // Static resources and the like: no controller method, nothing of a tenant's to protect.
            return true;
        }
        rules.check(method.getShortLogMessage(),
                method.getMethodAnnotation(Access.class),
                method.getMethodAnnotation(PlatformOnly.class),
                method.getMethodAnnotation(Unscoped.class),
                pathVariables(request));
        return true;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> pathVariables(HttpServletRequest request) {
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        return variables instanceof Map<?, ?> map ? (Map<String, String>) map : Map.of();
    }
}
