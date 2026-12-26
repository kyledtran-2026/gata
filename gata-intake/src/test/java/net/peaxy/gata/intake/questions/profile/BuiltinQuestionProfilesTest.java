package net.peaxy.gata.intake.questions.profile;

import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class BuiltinQuestionProfilesTest {

    @Test
    void everyBuiltinParsesAndHasExamples() {
        Map<String, BuiltinQuestionProfiles.Builtin> builtins = BuiltinQuestionProfiles.load(new YAMLMapper());

        assertThat(builtins).containsOnlyKeys(BuiltinQuestionProfiles.NAMES);
        builtins.values().forEach(b -> {
            assertThat(b.profile().description()).isNotBlank();
            assertThat(b.profile().examples()).isNotEmpty();
            assertThat(b.profile().systemPrompt()).contains(b.profile().audience());
        });
    }

    /** A file that is not listed is never loaded, and nothing else would say so. */
    @Test
    void everyProfileFileIsListed() throws Exception {
        Path folder = Path.of(BuiltinQuestionProfiles.class.getClassLoader()
                .getResource("question-profiles/technician.yaml").toURI()).getParent();
        try (Stream<Path> files = Files.list(folder)) {
            List<String> names = files.map(f -> f.getFileName().toString())
                    .filter(f -> f.endsWith(".yaml"))
                    .map(f -> f.substring(0, f.length() - ".yaml".length()))
                    .toList();
            assertThat(names).containsExactlyInAnyOrderElementsOf(BuiltinQuestionProfiles.NAMES);
        }
    }

    @Test
    void theDefaultIsABuiltin() {
        assertThat(BuiltinQuestionProfiles.NAMES).contains("technician");
    }
}
