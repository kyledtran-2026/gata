package net.peaxy.gata.intake.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Authenticates a request whose X-API-Key header matches one of the configured keys. A request
 * without a valid key passes through unauthenticated, and the authorization rules then reject it
 * with 401 through the entry point in {@link SecurityConfig}.
 */
final class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    static final String HEADER = "X-API-Key";
    private static final String PRINCIPAL = "api-client";

    private final List<byte[]> keys;
    private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();

    ApiKeyAuthenticationFilter(List<String> apiKeys) {
        this.keys = apiKeys.stream().map(k -> k.getBytes(UTF_8)).toList();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String presented = request.getHeader(HEADER);
        if (presented != null && matches(presented)) {
            SecurityContext context = contexts.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(PRINCIPAL, null,
                    AuthorityUtils.NO_AUTHORITIES));
            contexts.setContext(context);
        }
        chain.doFilter(request, response);
    }

    /**
     * Constant-time comparison against every key, without stopping at the first match, so response
     * timing does not reveal how much of a guessed key is correct.
     */
    private boolean matches(String presented) {
        byte[] candidate = presented.getBytes(UTF_8);
        boolean match = false;
        for (byte[] key : keys) {
            match |= MessageDigest.isEqual(key, candidate);
        }
        return match;
    }
}