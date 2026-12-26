package net.peaxy.gata.intake.questions.profile;

import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The question profiles shipped with GATA, read from {@code classpath:question-profiles/<name>.yaml}.
 *
 * <p>The names are listed here rather than found by scanning the classpath, so a stray YAML file
 * cannot become a profile and a missing one fails at startup. {@code BuiltinQuestionProfilesTest}
 * fails when a file in the folder is not listed.
 */
public final class BuiltinQuestionProfiles {

    /** Profiles shipped with GATA, in the order lists show them. */
    public static final List<String> NAMES = List.of(
            "technician", "truck-technician", "auto-mechanic", "electrician", "hvac-technician", "it-administrator",
            "legal", "paralegal",
            "nurse", "physician", "pharmacist", "pharmaceutical-representative",
            "human-resources");

    private BuiltinQuestionProfiles() {
    }

    /** A built-in profile: its YAML as shipped and the parsed fields. */
    public record Builtin(String name, String source, QuestionProfile profile) {
    }

    /** All built-in profiles by name. Fails if one is missing or invalid, which is a packaging error. */
    public static Map<String, Builtin> load(YAMLMapper yaml) {
        Map<String, Builtin> out = new LinkedHashMap<>();
        for (String name : NAMES) {
            String source = read("question-profiles/" + name + ".yaml");
            QuestionProfile profile = QuestionProfileParser.parseYaml(source, yaml);
            if (!profile.name().equals(name)) {
                throw new IllegalStateException("Built-in question profile file " + name + ".yaml declares name "
                        + profile.name());
            }
            out.put(name, new Builtin(name, source, profile));
        }
        return out;
    }

    private static String read(String resource) {
        try (InputStream in = BuiltinQuestionProfiles.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing built-in question profile " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
