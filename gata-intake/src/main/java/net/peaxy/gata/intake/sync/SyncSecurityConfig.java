package net.peaxy.gata.intake.sync;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * The sync API's own filter chain, matched on {@code /api/v1/sync/**} and ordered before the
 * administrative chain. A request there is decided by this chain alone, so the administrative
 * API key does not open the sync API, and a sync key opens nothing else.
 */
@Configuration
@EnableConfigurationProperties(SyncProperties.class)
public class SyncSecurityConfig {

    @Bean
    @Order(1)
    SecurityFilterChain syncFilterChain(HttpSecurity http, SyncKeyService keys, SyncProperties props) throws Exception {
        return http
                .securityMatcher("/api/v1/sync/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new SyncKeyFilter(keys, props.allowInsecure()), AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, ex) ->
                        SyncKeyFilter.problem(response, HttpStatus.UNAUTHORIZED,
                                "A valid sync key is required: Authorization: Bearer gsk_...")))
                .build();
    }
}
