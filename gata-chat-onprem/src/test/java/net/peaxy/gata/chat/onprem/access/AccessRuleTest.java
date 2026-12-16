package net.peaxy.gata.chat.onprem.access;

import net.peaxy.gata.chat.onprem.access.Access.Audience;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.core.type.filter.RegexPatternTypeFilter;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every endpoint states who may call it; a forgotten rule breaks the build.
 *
 * <p>Scans the classpath instead of a running context, so controllers behind a feature flag are
 * checked too and the test needs no database. {@code @RestController} is a {@code @Controller}, so
 * both are found. Controllers nested in test classes are left out.
 */
class AccessRuleTest {

    @Test
    void everyEndpointHasAnAccessRule() throws ClassNotFoundException {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        scanner.addExcludeFilter(new RegexPatternTypeFilter(Pattern.compile(".*Tests?\\$.*")));
        List<Method> endpoints = new ArrayList<>();
        for (BeanDefinition found : scanner.findCandidateComponents("net.peaxy.gata.chat")) {
            endpoints.addAll(endpoints(ClassUtils.forName(found.getBeanClassName(), getClass().getClassLoader())));
        }
        assertThat(endpoints).as("endpoints found; none means the scan is broken").isNotEmpty();
        assertThat(endpoints.stream().flatMap(e -> problems(e).stream())).isEmpty();
    }

    /** Not a controller, so the scan does not see it. */
    @SuppressWarnings("unused")
    static class Samples {

        @GetMapping("/forgotten")
        void forgotten() {
        }

        @GetMapping("/public")
        @Access(Audience.PUBLIC)
        void publicWithoutReason() {
        }

        @GetMapping("/user")
        @Access(Audience.USER)
        void correct() {
        }

        void notAnEndpoint() {
        }
    }

    @Test
    void reportsEachKindOfMistake() {
        assertThat(endpoints(Samples.class)).hasSize(3);
        assertThat(endpoints(Samples.class).stream().flatMap(e -> problems(e).stream()))
                .containsExactlyInAnyOrder(
                        "Samples.forgotten has no @Access rule",
                        "Samples.publicWithoutReason is PUBLIC and needs a reason");
    }

    /** Declared methods of the whole hierarchy: Spring also maps handlers that are not public. */
    private static List<Method> endpoints(Class<?> controller) {
        List<Method> methods = new ArrayList<>();
        for (Class<?> c = controller; c != null && c != Object.class; c = c.getSuperclass()) {
            methods.addAll(Arrays.asList(c.getDeclaredMethods()));
        }
        return methods.stream()
                .filter(m -> !m.isSynthetic() && AnnotatedElementUtils.hasAnnotation(m, RequestMapping.class))
                .toList();
    }

    private static List<String> problems(Method endpoint) {
        String name = endpoint.getDeclaringClass().getSimpleName() + "." + endpoint.getName();
        Access access = endpoint.getAnnotation(Access.class);
        if (access == null) {
            return List.of(name + " has no @Access rule");
        }
        return access.value() == Audience.PUBLIC && access.reason().isBlank()
                ? List.of(name + " is PUBLIC and needs a reason") : List.of();
    }
}
