package net.peaxy.gata.chat.onprem.access;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderNotFoundException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Two layers. The filter chain closes every path that is not listed here, so actuator endpoints and
 * library pages are never open by accident. Under {@code /api/} it lets requests through to
 * {@link AccessInterceptor}, which applies the rule written on the endpoint itself.
 *
 * <p>The API keeps no session and no cookie, so there is nothing for CSRF protection to protect.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig implements WebMvcConfigurer {

    private static final String[] API_DOCS = {"/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**"};

    private static final Logger LOG = LoggerFactory.getLogger(SecurityConfig.class);

    private final boolean localAdmin;

    public SecurityConfig(@Value("${gata.chat.access.local-admin:false}") boolean localAdmin) {
        this.localAdmin = localAdmin;
        if (localAdmin) {
            LOG.warn("Administrator endpoints are open to every program on this machine "
                    + "(gata.chat.access.local-admin=true). Development only.");
        }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AccessInterceptor(localAdmin));
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http,
                                 @Value("${springdoc.api-docs.enabled:false}") boolean apiDocs) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers("/api/**").permitAll();
                    auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
                    // With the documentation off, its paths answer like any other unknown path.
                    if (apiDocs) {
                        auth.requestMatchers(API_DOCS).permitAll();
                    }
                    // Errors are forwarded to /error; closing it would turn every error into a 401.
                    auth.requestMatchers("/error").permitAll();
                    auth.anyRequest().denyAll();
                })
                .exceptionHandling(e -> e.authenticationEntryPoint(SecurityConfig::unauthorized))
                .build();
    }

    /** The same RFC 9457 format as the errors of the API. */
    private static void unauthorized(HttpServletRequest request, HttpServletResponse response,
                                     AuthenticationException e) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(UTF_8.name());
        response.setContentType("application/problem+json");
        response.getWriter().write("""
                {"type":"about:blank","title":"Unauthorized","status":401,"detail":"This path is not open"}""");
    }

    /**
     * Rejects everything. Declaring it makes Spring Boot leave out the in-memory user with a
     * generated password that it creates otherwise.
     */
    @Bean
    AuthenticationManager noPasswordAuthentication() {
        return authentication -> {
            throw new ProviderNotFoundException("GATA-CHAT has no password sign-in");
        };
    }
}
