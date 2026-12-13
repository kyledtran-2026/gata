package net.peaxy.gata.intake.questions.profile;

import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.Map;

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

    @Test
    void theDefaultIsABuiltin() {
        assertThat(BuiltinQuestionProfiles.NAMES).contains("technician");
    }
}
