package net.peaxy.gata.intake.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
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
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

import java.io.IOException;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * API key authentication for every endpoint except the actuator health check and, when enabled,
 * the API documentation. Which key may do what is decided after authentication, per endpoint, by
 * {@code security.access.AccessInterceptor}.
 *
 * <p>The API is called by programs, not browsers, so there are no sessions, no login page, and no
 * CSRF protection (CSRF only matters when a browser sends credentials automatically, as with cookies).
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(ApiKeyProperties.class)
public class SecurityConfig {

    /**
     * The OpenAPI description and Swagger UI. A browser cannot send X-API-Key when it loads a page,
     * so these paths have no key; the calls made from Swagger UI's "Try it out" carry the key entered
     * in its Authorize dialog and are checked like any other request.
     */
    static final String[] API_DOCS = {"/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**"};

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, ApiKeyAuthenticator authenticator, ApiKeyProperties props,
                                    @Value("${springdoc.api-docs.enabled:false}") boolean apiDocs) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    // Container and load balancer health checks have no key.
                    auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
                    // Opened only when the documentation is on, so a deployment with it off answers
                    // 401 there like for any other unknown path, rather than revealing it exists.
                    if (apiDocs) {
                        auth.requestMatchers(API_DOCS).permitAll();
                    }
                    // Errors are forwarded to /error; permitting it keeps the real status (404, 400, ...)
                    // instead of turning every error into a 401.
                    auth.requestMatchers("/error").permitAll();
                    auth.anyRequest().authenticated();
                })
                .exceptionHandling(e -> e.authenticationEntryPoint(SecurityConfig::unauthorized))
                // Created here rather than as a @Component: a Filter bean would also be registered with the
                // servlet container and run a second time outside the security chain.
                .addFilterBefore(new ApiKeyAuthenticationFilter(authenticator, props.keys().expiryWarning()),
                        AnonymousAuthenticationFilter.class)
                .build();
    }

    /**
     * RFC 9457 problem detail, matching the format of the other API errors. The same answer for a
     * missing, unknown, revoked or expired key, so a caller cannot tell which; the reason for a known
     * key is in gata_api_key_events.
     */
    private static void unauthorized(HttpServletRequest request, HttpServletResponse response,
                                     AuthenticationException e) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(UTF_8.name());
        response.setContentType("application/problem+json");
        response.setHeader("WWW-Authenticate", "ApiKey header=\"" + ApiKeyAuthenticationFilter.HEADER + "\"");
        response.getWriter().write("""
                {"type":"about:blank","title":"Unauthorized","status":401,"detail":"Missing or invalid X-API-Key header"}""");
    }

    /**
     * GATA has no username/password login; API keys are checked by ApiKeyAuthenticationFilter,
     * which never calls an AuthenticationManager. Declaring one that rejects everything makes Spring
     * Boot's UserDetailsServiceAutoConfiguration back off, so no in-memory user with a generated
     * password is created. A SecurityFilterChain bean alone does not turn that user off.
     */
    @Bean
    AuthenticationManager noPasswordAuthentication() {
        return authentication -> {
            throw new ProviderNotFoundException("GATA accepts only API key authentication");
        };
    }
}
