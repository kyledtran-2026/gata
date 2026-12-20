package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.Level;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every admin API handler carries exactly one access rule (docs/intake/key-management-plan.md,
 * "Endpoint annotations"; decision D8). A forgotten rule must break the build, not open a tenant's data.
 *
 * <p>Scans the classpath for {@code @RestController} classes rather than reading Spring's handler
 * mapping from a running context, for two reasons: controllers behind feature flags (the dev API,
 * the LLM test endpoints) are checked too, though a test context would not create them; and the
 * test needs no database or context, so it runs in milliseconds with the unit tests.
 *
 * <p>Checked for each handler under {@code /api/} except the sync API (which its own filter chain
 * protects):
 * <ul>
 *   <li>exactly one of {@link Access}, {@link PlatformOnly}, {@link Unscoped};</li>
 *   <li>{@code @Access.param} is a path variable of every path the handler maps;</li>
 *   <li>the path segment before that variable is the type's {@link ResourceType#collection()}
 *       ({@code /runs/{runId}}, {@code /releases/{id}}), which catches an annotation copied with the
 *       wrong type;</li>
 *   <li>{@code @Unscoped.reason} is not blank.</li>
 * </ul>
 */
class AccessRegistryTest {

    private static final String BASE_PACKAGE = "net.peaxy.gata.intake";
    private static final String SYNC_API = "/api/v1/sync/";
    /** {name} or {name:regex}. */
    private static final Pattern VARIABLE = Pattern.compile("\\{([^}:]+)(?::[^}]*)?}");
    /** A path segment as the API writes collections: lower case words joined by hyphens. */
    private static final Pattern COLLECTION = Pattern.compile("[a-z]+(?:-[a-z]+)*");

    /** Guards against a scan that silently finds nothing (a moved package, a changed annotation). */
    private static final int MIN_CONTROLLERS = 25;
    private static final int MIN_HANDLERS = 100;

    record Handler(Class<?> controller, Method method, List<String> paths) {

        String name() {
            return controller.getSimpleName() + "." + method.getName() + " " + paths;
        }
    }

    @Test
    void everyAdminHandlerHasExactlyOneValidAccessRule() {
        List<Class<?>> controllers = controllers();
        List<Handler> handlers = handlers(controllers);
        assertTrue(controllers.size() >= MIN_CONTROLLERS,
                "Found only " + controllers.size() + " controllers under " + BASE_PACKAGE);
        assertTrue(handlers.size() >= MIN_HANDLERS, "Found only " + handlers.size() + " admin API handlers");

        List<String> problems = new ArrayList<>();
        for (Handler h : handlers) {
            problems.addAll(check(h));
        }
        assertTrue(problems.isEmpty(), () -> problems.size() + " access rule problems:\n  " + String.join("\n  ", problems));
    }

    @Test
    void syncApiHandlersCarryNoAdminRules() {
        // The sync chain decides those requests; an admin annotation there would be ignored, and misleading.
        List<String> problems = new ArrayList<>();
        for (Handler h : syncHandlers(controllers())) {
            if (ruleCount(h.method()) != 0) {
                problems.add(h.name() + " is in the sync API but carries an admin access annotation");
            }
        }
        assertTrue(problems.isEmpty(), () -> String.join("\n", problems));
    }

    @Test
    void everyResourceTypeHasItsOwnWellFormedCollection() {
        // Two types sharing a collection would let an annotation with either type pass for both.
        Set<String> seen = new HashSet<>();
        for (ResourceType type : ResourceType.values()) {
            assertTrue(COLLECTION.matcher(type.collection()).matches(),
                    () -> type + " has collection '" + type.collection() + "'; use lower case words joined by hyphens");
            assertTrue(seen.add(type.collection()), () -> type + " repeats the collection '" + type.collection() + "'");
        }
    }

    /** Handlers with every kind of mistake. Not a @RestController, so the scan above never sees it. */
    @SuppressWarnings("unused")
    static final class Mistakes {

        void forgotten() {
        }

        @PlatformOnly
        @Unscoped(level = Level.READ, reason = "x")
        void twoRules() {
        }

        @Unscoped(level = Level.READ, reason = " ")
        void noReason() {
        }

        @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
        void missingVariable() {
        }

        @Access(type = ResourceType.RUN, param = "projectId", level = Level.READ)
        void wrongType() {
        }

        @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
        void correct() {
        }
    }

    @Test
    void checkReportsEachKindOfMistake() {
        assertTrue(check(sample("forgotten", "/api/v1/runs/{runId}")).getFirst().contains("no access rule"));
        assertTrue(check(sample("twoRules", "/api/v1/things")).getFirst().contains("2 access rules"));
        assertTrue(check(sample("noReason", "/api/v1/things")).getFirst().contains("needs a reason"));
        assertTrue(check(sample("missingVariable", "/api/v1/runs/{id}")).getFirst().contains("is not a variable"));
        assertTrue(check(sample("wrongType", "/api/v1/projects/{projectId}/refresh")).getFirst()
                .contains("expects {projectId} after /runs/"));
        assertTrue(check(sample("correct", "/api/v1/runs/{runId:[0-9a-f-]+}/sections")).isEmpty(),
                "a variable with a regex counts");
    }

    @Test
    void pathsJoinAndSplitAsSpringDoes() {
        assertEquals("/api/v1/projects/{projectId}/query-instruction/history",
                join("/api/v1/projects/{projectId}/query-instruction", "/history"));
        assertEquals("/api/v1/version", join("/api/v1/version", ""));
        assertEquals("/api/v1/a", join("/api/v1/", "a"));
        assertEquals(Set.of("customerId", "keyId"), variables("/api/v1/customers/{customerId}/api-keys/{keyId}"));
        assertEquals("api-keys", segmentBefore("/api/v1/customers/{customerId}/api-keys/{keyId}", "keyId"));
    }

    private static Handler sample(String methodName, String path) {
        try {
            return new Handler(Mistakes.class, Mistakes.class.getDeclaredMethod(methodName), List.of(path));
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(e);
        }
    }

    static List<String> check(Handler h) {
        Method m = h.method();
        Access access = m.getAnnotation(Access.class);
        Unscoped unscoped = m.getAnnotation(Unscoped.class);
        int rules = ruleCount(m);
        if (rules != 1) {
            return List.of(h.name() + ": " + (rules == 0 ? "no access rule" : rules + " access rules")
                    + "; add exactly one of @Access, @PlatformOnly, @Unscoped");
        }
        List<String> problems = new ArrayList<>();
        if (unscoped != null && unscoped.reason().isBlank()) {
            problems.add(h.name() + ": @Unscoped needs a reason");
        }
        if (access != null) {
            for (String path : h.paths()) {
                if (!variables(path).contains(access.param())) {
                    problems.add(h.name() + ": @Access param '" + access.param() + "' is not a variable of " + path);
                    continue;
                }
                String before = segmentBefore(path, access.param());
                String expected = access.type().collection();
                if (!expected.equals(before)) {
                    problems.add(h.name() + ": @Access type " + access.type() + " expects {" + access.param()
                            + "} after /" + expected + "/, but it follows /" + before + "/ in " + path);
                }
            }
        }
        return problems;
    }

    private static int ruleCount(Method m) {
        return (m.isAnnotationPresent(Access.class) ? 1 : 0)
                + (m.isAnnotationPresent(PlatformOnly.class) ? 1 : 0)
                + (m.isAnnotationPresent(Unscoped.class) ? 1 : 0);
    }

    private static List<Class<?>> controllers() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> found = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents(BASE_PACKAGE)) {
            try {
                found.add(ClassUtils.forName(definition.getBeanClassName(), AccessRegistryTest.class.getClassLoader()));
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }
        found.sort(Comparator.comparing(Class::getName));
        return found;
    }

    private static List<Handler> handlers(List<Class<?>> controllers) {
        return allHandlers(controllers).stream()
                .filter(h -> h.paths().stream().anyMatch(p -> p.startsWith("/api/") && !p.startsWith(SYNC_API)))
                .toList();
    }

    private static List<Handler> syncHandlers(List<Class<?>> controllers) {
        return allHandlers(controllers).stream()
                .filter(h -> h.paths().stream().anyMatch(p -> p.startsWith(SYNC_API)))
                .toList();
    }

    private static List<Handler> allHandlers(List<Class<?>> controllers) {
        List<Handler> handlers = new ArrayList<>();
        for (Class<?> controller : controllers) {
            RequestMapping type = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
            String[] prefixes = type == null ? new String[0] : paths(type);
            for (Method method : controller.getDeclaredMethods()) {
                RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                if (mapping == null || method.isBridge() || method.isSynthetic()) {
                    continue;
                }
                handlers.add(new Handler(controller, method, combine(prefixes, paths(mapping))));
            }
        }
        return handlers;
    }

    /** path and value are aliases on @RequestMapping; the merged annotation fills both. */
    private static String[] paths(RequestMapping mapping) {
        return mapping.path().length > 0 ? mapping.path() : mapping.value();
    }

    private static List<String> combine(String[] prefixes, String[] paths) {
        List<String> combined = new ArrayList<>();
        for (String prefix : prefixes.length == 0 ? new String[]{""} : prefixes) {
            for (String path : paths.length == 0 ? new String[]{""} : paths) {
                combined.add(join(prefix, path));
            }
        }
        return combined;
    }

    static String join(String prefix, String path) {
        String a = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
        String b = path.isEmpty() || path.startsWith("/") ? path : "/" + path;
        String joined = a + b;
        return joined.isEmpty() ? "/" : joined;
    }

    static Set<String> variables(String path) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = VARIABLE.matcher(path);
        while (m.find()) {
            names.add(m.group(1));
        }
        return names;
    }

    /** The literal segment just before {@code {param}}, or "" when the variable is the first segment. */
    static String segmentBefore(String path, String param) {
        List<String> segments = Arrays.stream(path.split("/")).filter(s -> !s.isEmpty()).toList();
        for (int i = 0; i < segments.size(); i++) {
            Matcher m = VARIABLE.matcher(segments.get(i));
            if (m.matches() && m.group(1).equals(param)) {
                return i == 0 ? "" : segments.get(i - 1);
            }
        }
        return "";
    }
}
