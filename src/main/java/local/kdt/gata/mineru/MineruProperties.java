package local.kdt.gata.mineru;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * MinerU API settings ({@code gata.mineru.*}).
 *
 * <p>In {@link Mode#ROUTER} mode every call goes to {@code routerUrl}. In {@link Mode#INSTANCES}
 * mode GATA picks one of {@code instances} for each submission and sends every later call for
 * that task to the same instance, because MinerU keeps task state in the memory of the instance
 * that accepted it.
 *
 * <p>Durations use Spring's format ({@code 10s}, {@code 45m}), so units are explicit in YAML.
 */
@Validated
@ConfigurationProperties("gata.mineru")
public record MineruProperties(
        @NotNull @DefaultValue("instances") Mode mode,
        URI routerUrl,
        @DefaultValue List<URI> instances,
        /* Time to open a TCP connection. */
        @NotNull @DefaultValue("10s") Duration connectTimeout,
        /* Time to send a request and receive the response headers. Must cover uploading the largest file. */
        @NotNull @DefaultValue("180s") Duration readTimeout,
        /* Time allowed for a /health call when choosing an instance. */
        @NotNull @DefaultValue("3s") Duration healthTimeout,
        @NotNull @DefaultValue("5s") Duration pollInterval,
        /* Longest a single parse may take before the task is abandoned and submitted again. */
        @NotNull @DefaultValue("45m") Duration taskTimeout,
        @Valid @DefaultValue ParseOptions parseOptions) {

    public enum Mode { ROUTER, INSTANCES }

    /** Form fields sent with every /tasks submission. Names must match the deployed MinerU version. */
    public record ParseOptions(
            @NotBlank @DefaultValue("en") String lang,
            @NotBlank @DefaultValue("pipeline") String backend,
            @NotBlank @DefaultValue("auto") String parseMethod,
            @DefaultValue("true") boolean formulaEnable,
            @DefaultValue("true") boolean tableEnable) {
    }

    public MineruProperties {
        Objects.requireNonNull(mode, "gata.mineru.mode is required");
        // ${MINERU_ROUTER_URL:} binds to an empty URI rather than null.
        routerUrl = routerUrl == null || routerUrl.toString().isBlank() ? null : withoutTrailingSlash(routerUrl);
        // Trailing slashes are removed so the URL stored on a run always matches the configured one.
        instances = instances == null ? List.of() : instances.stream()
                .filter(u -> u != null && !u.toString().isBlank())
                .map(MineruProperties::withoutTrailingSlash)
                .distinct()
                .toList();
        switch (mode) {
            case ROUTER -> {
                if (routerUrl == null) {
                    throw new IllegalArgumentException("gata.mineru.router-url is required when gata.mineru.mode is router");
                }
            }
            case INSTANCES -> {
                if (instances.isEmpty()) {
                    throw new IllegalArgumentException("gata.mineru.instances needs at least one URL when gata.mineru.mode is instances");
                }
            }
        }
        requirePositive(pollInterval, "poll-interval");
        requirePositive(taskTimeout, "task-timeout");
    }

    /** Base URLs whose health is reported: the router, or every instance. */
    public List<URI> baseUrls() {
        return mode == Mode.ROUTER ? List.of(routerUrl) : instances;
    }

    private static URI withoutTrailingSlash(URI uri) {
        String s = uri.toString();
        return s.endsWith("/") ? URI.create(s.substring(0, s.length() - 1)) : uri;
    }

    private static void requirePositive(Duration d, String name) {
        if (d == null || d.isZero() || d.isNegative()) {
            throw new IllegalArgumentException("gata.mineru." + name + " must be positive");
        }
    }
}
