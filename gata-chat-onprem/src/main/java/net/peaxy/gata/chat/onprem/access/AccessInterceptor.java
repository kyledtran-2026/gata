package net.peaxy.gata.chat.onprem.access;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.peaxy.gata.chat.core.error.ChatException;
import org.jspecify.annotations.Nullable;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Set;

/**
 * Applies {@link Access} before a handler runs. GATA-CHAT has no source of identity, so only PUBLIC
 * endpoints answer and everything else is refused: an endpoint written for users or administrators
 * stays closed rather than open to everyone.
 *
 * <p>For development, {@code gata.chat.access.local-admin} opens the ADMIN endpoints to calls from the
 * machine the application runs on. USER endpoints stay closed: their handlers need to know who asks.
 *
 * <p>Handlers of libraries (springdoc, the error controller) have no rule to carry. The security
 * filter chain decides which of their paths are open.
 */
final class AccessInterceptor implements HandlerInterceptor {

    private static final String OWN_PACKAGE = "net.peaxy.gata.";
    private static final Set<String> LOCAL_NAMES = Set.of("localhost", "127.0.0.1", "[::1]");

    private final boolean localAdmin;

    AccessInterceptor(boolean localAdmin) {
        this.localAdmin = localAdmin;
    }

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
        boolean open = switch (access.value()) {
            case PUBLIC -> true;
            case USER -> false;
            case ADMIN -> localAdmin && isLocal(request);
        };
        if (!open) {
            throw new ChatException.NotSignedIn("This endpoint needs a signed-in user");
        }
        return true;
    }

    /**
     * Whether a program on this machine makes the call for itself. The address alone is not enough: a
     * reverse proxy here passes on calls of others, and a web page open in a browser here can send
     * requests to localhost. The first adds forwarding headers; the second has the page's own origin,
     * or its own host name when the page points that name to this machine.
     */
    private static boolean isLocal(HttpServletRequest request) {
        return isLoopback(request.getRemoteAddr())
                && request.getHeader("Forwarded") == null && request.getHeader("X-Forwarded-For") == null
                && LOCAL_NAMES.contains(request.getServerName())
                && isLocalOrigin(request.getHeader("Origin"));
    }

    private static boolean isLoopback(String address) {
        try {
            return InetAddress.getByName(address).isLoopbackAddress(); // an address, so nothing is looked up
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /** Programs other than browsers send none. */
    private static boolean isLocalOrigin(@Nullable String origin) {
        if (origin == null) {
            return true;
        }
        try {
            String host = URI.create(origin).getHost();
            return host != null && LOCAL_NAMES.contains(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
