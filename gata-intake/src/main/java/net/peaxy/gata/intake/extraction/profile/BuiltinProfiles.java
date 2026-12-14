package net.peaxy.gata.intake.extraction.profile;

import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The profiles shipped with GATA, read from {@code classpath:extraction-profiles/<name>.yaml}.
 *
 * <p>The names are listed here rather than found by scanning the classpath, so a stray YAML file
 * cannot become a profile and a missing one fails at startup.
 */
public final class BuiltinProfiles {

    /**
     * Profiles shipped with GATA. Recommendations list profiles with equal scores in this order, so
     * generic, which assumes the least about a document, comes first.
     */
    public static final List<String> NAMES = List.of("generic", "mil-std");

    /** The profile used when nothing else is configured and no other profile scores higher. */
    public static final String FALLBACK = "generic";

    private BuiltinProfiles() {
    }

    /** A built-in profile: its YAML as shipped and the parsed rules. */
    public record Builtin(String name, String source, ExtractionProfile profile) {
    }

    /** All built-in profiles by name. Fails if one is missing or invalid, which is a packaging error. */
    public static Map<String, Builtin> load(YAMLMapper yaml) {
        Map<String, Builtin> out = new LinkedHashMap<>();
        for (String name : NAMES) {
            String source = read("extraction-profiles/" + name + ".yaml");
            ExtractionProfile profile = ProfileParser.parseYaml(source, yaml);
            if (!profile.name().equals(name)) {
                throw new IllegalStateException("Built-in profile file " + name + ".yaml declares name " + profile.name());
            }
            out.put(name, new Builtin(name, source, profile));
        }
        return out;
    }

    private static String read(String resource) {
        try (InputStream in = BuiltinProfiles.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing built-in profile " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
