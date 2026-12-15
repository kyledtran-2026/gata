package net.peaxy.gata.intake.sync;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Authenticates sync requests by their {@code Authorization: Bearer gsk_...} key. Runs only in the
 * sync filter chain ({@link SyncSecurityConfig}); it is not a bean, so Spring Boot does not also
 * register it for every request. A request without a valid key passes on unauthenticated and the
 * chain's entry point answers 401. Over plain HTTP the request is refused with 403 unless
 * {@code gata.sync.allow-insecure} is set, because the key is a bearer secret.
 */
final class SyncKeyFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final SyncKeyService keys;
    private final boolean allowInsecure;
    private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();

    SyncKeyFilter(SyncKeyService keys, boolean allowInsecure) {
        this.keys = keys;
        this.allowInsecure = allowInsecure;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // isSecure() reflects X-Forwarded-Proto when server.forward-headers-strategy is set, so TLS
        // ended at a proxy counts as secure.
        if (!request.isSecure() && !allowInsecure) {
            problem(response, HttpStatus.FORBIDDEN, "The sync API is served over HTTPS only");
            return;
        }
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            keys.authenticate(header.substring(BEARER.length()).strip()).ifPresent(principal -> {
                SecurityContext context = contexts.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null,
                        AuthorityUtils.NO_AUTHORITIES));
                contexts.setContext(context);
            });
        }
        chain.doFilter(request, response);
    }

    static void problem(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + status.getReasonPhrase()
                + "\",\"status\":" + status.value() + ",\"detail\":\"" + detail + "\"}");
    }
}
