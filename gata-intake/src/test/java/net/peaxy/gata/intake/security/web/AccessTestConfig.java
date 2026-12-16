package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.core.util.Hashes;
import net.peaxy.gata.intake.security.ApiKeyAuthenticator;
import net.peaxy.gata.intake.security.ApiKeyStore;
import net.peaxy.gata.intake.security.CurrentCaller;
import net.peaxy.gata.intake.security.KeyEvents;
import net.peaxy.gata.intake.security.SecurityConfig;
import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.access.AccessRules;
import net.peaxy.gata.intake.security.access.TenantResolver;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * The security parts of the application for {@code @WebMvcTest} slices: the real filter chain, entry
 * point, authenticator, event writer, access rules and guard. A slice already picks up
 * {@code AccessWebConfig} (a WebMvcConfigurer) and the exception handlers (controller advice); the
 * components below are not scanned in a slice, so they are imported.
 *
 * <p>Only the database is replaced: {@link TestKeys} is both the key store and the tenant resolver.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({SecurityConfig.class, ApiKeyAuthenticator.class, KeyEvents.class, CurrentCaller.class,
        AccessGuard.class, AccessRules.class})
public class AccessTestConfig {

    /**
     * gata.security.api-keys with both accepted forms. Set from a {@code @DynamicPropertySource}
     * method because the hashed entry is computed, and an annotation value must be a constant.
     */
    public static void platformKeys(DynamicPropertyRegistry registry) {
        registry.add("gata.security.api-keys",
                () -> TestKeys.PLATFORM_PLAIN + ",sha256:" + Hashes.sha256Hex(TestKeys.PLATFORM_HASHED));
    }

    /**
     * One bean, injected wherever an {@link ApiKeyStore} or a {@link TenantResolver} is needed. Two
     * more beans returning the same object would make each of those injections ambiguous.
     */
    @Bean
    TestKeys testKeys() {
        return new TestKeys();
    }
}
