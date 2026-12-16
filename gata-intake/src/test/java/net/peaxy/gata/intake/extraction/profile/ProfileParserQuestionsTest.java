package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.questions.settings.QuestionOverrides;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.EnumSet;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The {@code questions} section of extraction profiles: the family layer of the question settings. */
class ProfileParserQuestionsTest {

    private static final YAMLMapper YAML = new YAMLMapper();

    /** The smallest valid profile; each test appends its own questions section. */
    private static final String BASE = """
            name: q
            structure:
              headings: []
            """;

    @Test
    void aProfileWithoutTheSectionSetsNothing() {
        assertThat(parse(BASE).questions()).isEqualTo(QuestionOverrides.NONE);
    }

    @Test
    void readsEveryKey() {
        ExtractionProfile p = parse(BASE + """
                questions:
                  perChunk: 5
                  perKind: {figure: 3, TABLE_DESCRIPTION: 0}
                  kinds: [text, table_rows]
                  minTokens: 60
                """);

        assertThat(p.questions()).isEqualTo(new QuestionOverrides(5,
                Map.of(ChunkKind.FIGURE, 3, ChunkKind.TABLE_DESCRIPTION, 0),
                EnumSet.of(ChunkKind.TEXT, ChunkKind.TABLE_ROWS), 60));
    }

    @Test
    void keysLeftOutAreNotSet() {
        QuestionOverrides q = parse(BASE + """
                questions:
                  perKind: {TABLE_DESCRIPTION: 2}
                """).questions();

        assertThat(q.perChunk()).isNull();
        assertThat(q.kinds()).isNull();
        assertThat(q.minTokens()).isNull();
        assertThat(q.perKind()).containsExactly(Map.entry(ChunkKind.TABLE_DESCRIPTION, 2));
    }

    @Test
    void perChunkZeroIsKeptAsSet() {
        assertThat(parse(BASE + """
                questions:
                  perChunk: 0
                """).questions().perChunk()).isZero();
    }

    @Test
    void refusesAnEmptyKindList() {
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
                  perKind: {PICTURE: 3, FIGURE: 30, TEXT: null}
                  kinds: [TEXT, PARAGRAPH]
                  minTokens: -1
                  count: 3
                """))
                .isInstanceOfSatisfying(ExtractionProfileException.Invalid.class, e -> assertThat(e.problems())
                        .containsExactlyInAnyOrder(
                                "questions.count: unknown key; allowed: [kinds, minTokens, perChunk, perKind]",
                                "questions.perChunk: must be between 0 and 20",
                                "questions.perKind.PICTURE: 'PICTURE' is not one of "
                                        + "[TEXT, TABLE_DESCRIPTION, TABLE_ROWS, DRAWING, FIGURE]",
                                "questions.perKind.FIGURE: must be between 0 and 20",
                                "questions.perKind.TEXT: must be a whole number",
                                "questions.kinds[1]: 'PARAGRAPH' is not one of "
                                        + "[TEXT, TABLE_DESCRIPTION, TABLE_ROWS, DRAWING, FIGURE]",
                                "questions.minTokens: must be between 0 and 8192"));
    }

    @Test
    void theBuiltinsSetNoQuestionSettings() {
        // A built-in that set counts would win over every project's settings, since a family comes first.
        BuiltinProfiles.load(YAML).values().forEach(b ->
                assertThat(b.profile().questions()).as(b.name()).isEqualTo(QuestionOverrides.NONE));
    }

    @Test
    void theShorterConstructorsSetNothing() {
        ExtractionProfile p = parse(BASE);
        ExtractionProfile withoutTables = new ExtractionProfile(p.name(), p.description(), p.structure(), p.chunking());

        assertThat(withoutTables.questions()).isEqualTo(QuestionOverrides.NONE);
    }

    private static ExtractionProfile parse(String yaml) {
        return ProfileParser.parseYaml(yaml, YAML);
    }
}
