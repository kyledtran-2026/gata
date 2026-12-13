package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.chunking.ChunkKind;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.EnumSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The {@code questions} section of extraction profiles. */
class ProfileParserQuestionsTest {

    private static final YAMLMapper YAML = new YAMLMapper();

    /** The smallest valid profile; each test appends its own questions section. */
    private static final String BASE = """
            name: q
            structure:
              headings: []
            """;

    @Test
    void aProfileWithoutTheSectionGetsTheDefaults() {
        ExtractionProfile p = parse(BASE);

        assertThat(p.questions()).isEqualTo(ExtractionProfile.Questions.DEFAULT);
        assertThat(p.questions().enabled()).isTrue();
    }

    @Test
    void readsEveryKey() {
        ExtractionProfile p = parse(BASE + """
                questions:
                  perChunk: 5
                  kinds: [text, table_rows]
                  minTokens: 60
                """);

        assertThat(p.questions()).isEqualTo(
                new ExtractionProfile.Questions(5, EnumSet.of(ChunkKind.TEXT, ChunkKind.TABLE_ROWS), 60));
    }

    @Test
    void keysLeftOutTakeTheirDefaults() {
        ExtractionProfile p = parse(BASE + """
                questions:
                  perChunk: 15
                """);

        assertThat(p.questions().perChunk()).isEqualTo(15);
        assertThat(p.questions().kinds()).isEqualTo(ExtractionProfile.Questions.DEFAULT.kinds());
        assertThat(p.questions().minTokens()).isEqualTo(ExtractionProfile.Questions.DEFAULT.minTokens());
    }

    @Test
    void perChunkZeroTurnsQuestionsOff() {
        ExtractionProfile p = parse(BASE + """
                questions:
                  perChunk: 0
                  kinds: [TEXT]
                """);

        assertThat(p.questions()).isEqualTo(ExtractionProfile.Questions.OFF);
        assertThat(p.questions().enabled()).isFalse();
    }

    @Test
    void refusesAnEmptyKindListWithACount() {
        assertThatThrownBy(() -> parse(BASE + """
                questions:
                  perChunk: 10
                  kinds: []
                """))
                .isInstanceOfSatisfying(ExtractionProfileException.Invalid.class, e -> assertThat(e.problems())
                        .containsExactly("questions.kinds: must name at least one chunk kind; set perChunk: 0 to turn questions off"));
    }

    @Test
    void listsEveryProblemInTheSection() {
        assertThatThrownBy(() -> parse(BASE + """
                questions:
                  perChunk: 21
                  kinds: [TEXT, PARAGRAPH]
                  minTokens: -1
                  count: 3
                """))
                .isInstanceOfSatisfying(ExtractionProfileException.Invalid.class, e -> assertThat(e.problems())
                        .containsExactlyInAnyOrder(
                                "questions.count: unknown key; allowed: [kinds, minTokens, perChunk]",
                                "questions.perChunk: must be between 0 and 20",
                                "questions.kinds[1]: 'PARAGRAPH' is not one of "
                                        + "[TEXT, TABLE_DESCRIPTION, TABLE_ROWS, DRAWING, FIGURE]",
                                "questions.minTokens: must be between 0 and 8192"));
    }

    @Test
    void theRecordRefusesValuesTheParserWouldRefuse() {
        assertThatThrownBy(() -> new ExtractionProfile.Questions(21, EnumSet.of(ChunkKind.TEXT), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExtractionProfile.Questions(5, EnumSet.of(ChunkKind.TEXT), -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theBuiltinsStateTheDefaults() {
        BuiltinProfiles.load(YAML).values().forEach(b ->
                assertThat(b.profile().questions()).as(b.name()).isEqualTo(ExtractionProfile.Questions.DEFAULT));
    }

    @Test
    void theShorterConstructorsUseTheDefaults() {
        ExtractionProfile p = parse(BASE);
        ExtractionProfile withoutTables = new ExtractionProfile(p.name(), p.description(), p.structure(), p.chunking());

        assertThat(withoutTables.questions()).isEqualTo(ExtractionProfile.Questions.DEFAULT);
    }

    private static ExtractionProfile parse(String yaml) {
        return ProfileParser.parseYaml(yaml, YAML);
    }
}
