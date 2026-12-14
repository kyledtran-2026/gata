package net.peaxy.gata.intake.version;

import net.peaxy.gata.intake.enrichment.image.ImageDescriber;
import net.peaxy.gata.intake.extraction.table.TableDescriber;
import net.peaxy.gata.intake.llm.LlmService;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What produced the data: the application build, the prompt versions, and the configured models.
 *
 * <p>The version comes from {@code META-INF/build-info.properties}, which the spring-boot-maven-plugin
 * {@code build-info} goal writes from the pom's {@code <version>} on every Maven build. A release
 * build sets the version (for example {@code mvn versions:set -DnewVersion=1.2.0}); development
 * builds keep the pom's SNAPSHOT version. When the app runs from an IDE build that skipped Maven,
 * there is no build-info file and the version is reported as {@value #UNKNOWN}.
 *
 * <p>Prompt versions are reported separately from the application version because most releases
 * change code that does not touch what a model is asked; only a prompt version change makes
 * stored descriptions out of date.
 */
@Component
public class AppVersion {

    static final String UNKNOWN = "unknown";

    /**
     * @param version   pom version of the running build, or {@value #UNKNOWN}
     * @param buildTime when Maven built it; null when unknown
     * @param prompts   prompt version per model-backed step, keyed by step code
     * @param models    configured model per role
     */
    public record Info(String application, String version, @Nullable Instant buildTime,
                       Map<String, String> prompts, Map<String, String> models) {
    }

    private final @Nullable BuildProperties build;
    private final LlmService llm;

    public AppVersion(ObjectProvider<BuildProperties> build, LlmService llm) {
        this.build = build.getIfAvailable();
        this.llm = llm;
    }

    /** The running build's version, recorded with runs and their results. */
    public String version() {
        return build == null || build.getVersion() == null ? UNKNOWN : build.getVersion();
    }

    public Info info() {
        Map<String, String> prompts = new LinkedHashMap<>();
        prompts.put("image_description", ImageDescriber.PROMPT_VERSION);
        prompts.put("table_extraction", TableDescriber.PROMPT_VERSION);
        Map<String, String> models = new LinkedHashMap<>();
        models.put("chat", llm.configuredModel(LlmService.Role.CHAT));
        models.put("vision", llm.configuredModel(LlmService.Role.VISION));
        return new Info(build == null || build.getName() == null ? "gata" : build.getName(), version(),
                build == null ? null : build.getTime(), prompts, models);
    }
}
