package net.peaxy.gata.intake.security.access;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registers {@link AccessInterceptor} for the admin API. The sync API is excluded: its requests carry
 * a sync key, not an admin principal, and its own filter chain checks the key's project.
 */
@Configuration
public class AccessWebConfig implements WebMvcConfigurer {

    static final String ADMIN_API = "/api/**";
    static final String SYNC_API = "/api/v1/sync/**";

    private final AccessRules rules;

    public AccessWebConfig(AccessRules rules) {
        this.rules = rules;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AccessInterceptor(rules))
                .addPathPatterns(ADMIN_API)
                .excludePathPatterns(SYNC_API);
    }
}
