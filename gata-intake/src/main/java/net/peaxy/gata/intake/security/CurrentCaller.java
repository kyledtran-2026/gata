package net.peaxy.gata.intake.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * The only reader of the admin API principal (docs/intake/tenancy-readiness.md, R5). Workers and
 * schedulers never use it: their scope comes from the row they claimed, not from a request.
 */
@Component
public class CurrentCaller {

    public ApiPrincipal get() {
        Authentication auth = SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof ApiPrincipal principal) {
            return principal;
        }
        throw new IllegalStateException("No API principal: called outside an authenticated admin request");
    }
}
