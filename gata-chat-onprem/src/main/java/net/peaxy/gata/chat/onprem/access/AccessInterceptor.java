package net.peaxy.gata.chat.onprem.access;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.peaxy.gata.chat.core.error.ChatException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Applies {@link Access} before a handler runs. GATA-CHAT has no source of identity, so only PUBLIC
 * endpoints answer and everything else is refused: an endpoint written for users or administrators
 * stays closed rather than open to everyone.
 *
 * <p>Handlers of libraries (springdoc, the error controller) have no rule to carry. The security
 * filter chain decides which of their paths are open.
 */
final class AccessInterceptor implements HandlerInterceptor {

    private static final String OWN_PACKAGE = "net.peaxy.gata.";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)
                || !method.getMethod().getDeclaringClass().getName().startsWith(OWN_PACKAGE)) {
            return true;
        }
        Access access = method.getMethodAnnotation(Access.class);
        if (access == null) {
            throw new ChatException.Forbidden("This endpoint has no access rule");
        }
        return switch (access.value()) {
            case PUBLIC -> true;
            case USER, ADMIN -> throw new ChatException.NotSignedIn("This endpoint needs a signed-in user");
        };
    }
}
