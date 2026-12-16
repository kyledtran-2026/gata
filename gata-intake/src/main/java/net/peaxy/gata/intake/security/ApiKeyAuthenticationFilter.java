package net.peaxy.gata.intake.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Authenticates a request by its X-API-Key header through {@link ApiKeyAuthenticator}, and puts the
 * resulting {@link ApiPrincipal} in the security context. A request without a valid key passes
 * through unauthenticated, and the authorization rules then reject it with 401 through the entry
 * point in {@link SecurityConfig}.
 *
 * <p>For the length of the request the key is in the MDC as {@code keyRef}, so every log line names
 * the key that caused it. When the key expires within {@code gata.security.keys.expiry-warning}, the
 * response carries {@code Gata-Key-Expires}, so a tool can warn before it starts failing.
 *
 * <p>The client address is {@code getRemoteAddr()}, which reflects X-Forwarded-For only when
 * {@code server.forward-headers-strategy} is set, as for the sync API behind a proxy.
 */
final class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    static final String HEADER = "X-API-Key";
    static final String EXPIRES_HEADER = "Gata-Key-Expires";
    static final String MDC_KEY = "keyRef";

    private final ApiKeyAuthenticator authenticator;
    private final Duration expiryWarning;
    private final Clock clock;
    private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();

    ApiKeyAuthenticationFilter(ApiKeyAuthenticator authenticator, Duration expiryWarning) {
        this(authenticator, expiryWarning, Clock.systemUTC());
    }

    ApiKeyAuthenticationFilter(ApiKeyAuthenticator authenticator, Duration expiryWarning, Clock clock) {
        this.authenticator = authenticator;
        this.expiryWarning = expiryWarning;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String presented = request.getHeader(HEADER);
        Optional<ApiPrincipal> principal = presented == null || presented.isBlank() ? Optional.empty()
                : authenticator.authenticate(presented.strip(), request.getRemoteAddr(),
                request.getMethod() + " " + request.getRequestURI());
        if (principal.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        ApiPrincipal caller = principal.get();
        SecurityContext context = contexts.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(caller, null,
                AuthorityUtils.NO_AUTHORITIES));
        contexts.setContext(context);
        Instant expires = caller.expiresAt();
        if (expires != null && expires.isBefore(clock.instant().plus(expiryWarning))) {
            // Set before the chain runs: headers cannot be added once the response is committed.
            response.setHeader(EXPIRES_HEADER, expires.toString());
        }
        MDC.put(MDC_KEY, caller.keyRef());
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}
