package net.peaxy.gata.intake.extraction.language;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ProjectLanguageTest {

    private static final String MIGRATION = "db/migration/V1_22__project_language.sql";
    private static final Pattern CHECK_LIST = Pattern.compile("CHECK \\(language IN \\(([^)]*)\\)\\)");

    @Test
    void bothChecksHoldExactlyTheCodes() throws IOException {
        List<String> codes = Arrays.stream(ProjectLanguage.values()).map(ProjectLanguage::code).toList();

        List<List<String>> checks = CHECK_LIST.matcher(migration()).results()
                .map(ProjectLanguageTest::literals)
                .toList();

        assertThat(checks).as("one CHECK per column").hasSize(2).allSatisfy(c -> assertThat(c).isEqualTo(codes));
    }

    @Test
    void aProjectWithoutAChoiceIsEnglish() {
        assertThat(ProjectLanguage.DEFAULT.code()).isEqualTo("en");
    }

    @Test
    void parseTakesACodeInAnyCase() {
        assertThat(ProjectLanguage.parse(" FR ")).isEqualTo(ProjectLanguage.FRENCH);
        for (ProjectLanguage language : ProjectLanguage.values()) {
            assertThat(ProjectLanguage.parse(language.code())).isEqualTo(language);
        }
    }

    @Test
    void parseRefusesAnythingElseAndNamesTheCodes() {
        for (String text : List.of("", "nl", "English", "en-US")) {
            assertThatIllegalArgumentException().isThrownBy(() -> ProjectLanguage.parse(text))
                    .withMessageContaining("'" + text + "'")
                    .withMessageContaining("en (English), fr (French)");
        }
    }

    @Test
    void jsonCarriesTheCode() {
        JsonMapper json = JsonMapper.builder().build();

        assertThat(json.writeValueAsString(ProjectLanguage.SPANISH)).isEqualTo("\"es\"");
        assertThat(json.readValue("\"ES\"", ProjectLanguage.class)).isEqualTo(ProjectLanguage.SPANISH);
    }

    private static List<String> literals(java.util.regex.MatchResult check) {
        Matcher m = Pattern.compile("'([^']*)'").matcher(check.group(1));
        return m.results().map(r -> r.group(1)).toList();
    }

    private static String migration() throws IOException {
        try (InputStream in = ProjectLanguageTest.class.getClassLoader().getResourceAsStream(MIGRATION)) {
            assertThat(in).as(MIGRATION).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
