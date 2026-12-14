package net.peaxy.gata.intake.questions.profile;

import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuestionProfileParserTest {

    private static final YAMLMapper YAML = new YAMLMapper();

    @Test
    void readsAProfile() {
        QuestionProfile p = parse("""
                name: field-tech
                description: Field technicians
                audience: >
                  Field technicians who
                  service pumps.
                examples:
                  - "  How do I   bleed the pump?  "
                  - What is the relief valve setting?
                """);

        assertThat(p.name()).isEqualTo("field-tech");
        assertThat(p.description()).isEqualTo("Field technicians");
        // Folded scalar joins the lines; the trailing newline is stripped.
        assertThat(p.audience()).isEqualTo("Field technicians who service pumps.");
        // Inner whitespace collapsed, so an example is shown to the model as one clean line.
        assertThat(p.examples()).containsExactly("How do I bleed the pump?", "What is the relief valve setting?");
    }

    @Test
    void examplesAndDescriptionAreOptional() {
        QuestionProfile p = parse("""
                name: minimal
                audience: Plant operators.
                """);

        assertThat(p.description()).isEmpty();
        assertThat(p.examples()).isEmpty();
    }

    @Test
    void listsEveryProblemAtOnce() {
        assertThatThrownBy(() -> parse("""
                name: Bad Name
                example:
                  - typo in the key
                """))
                .isInstanceOfSatisfying(QuestionProfileException.Invalid.class, e -> assertThat(e.problems())
                        .anySatisfy(m -> assertThat(m).startsWith("name:"))
                        .anySatisfy(m -> assertThat(m).startsWith("example: unknown key"))
                        .anySatisfy(m -> assertThat(m).isEqualTo("audience: is required"))
                        .hasSize(3));
    }

    @Test
    void rejectsTooManyExamples() {
        assertThatThrownBy(() -> parse("""
                name: many
                audience: Operators.
                examples: [q one?, q two?, q three?, q four?, q five?, q six?]
                """))
                .isInstanceOfSatisfying(QuestionProfileException.Invalid.class,
                        e -> assertThat(e.problems()).containsExactly("examples: has 6 questions; at most 5"));
    }

    @Test
    void rejectsRepeatedAndBlankExamples() {
        assertThatThrownBy(() -> parse("""
                name: repeats
                audience: Operators.
                examples:
                  - How is the pump started?
                  - how is the PUMP started?
                  - ""
                """))
                .isInstanceOfSatisfying(QuestionProfileException.Invalid.class, e -> assertThat(e.problems())
                        .containsExactly("examples[1]: repeats an earlier example", "examples[2]: must be a non-empty question"));
    }

    @Test
    void rejectsALongAudience() {
        String audience = "x".repeat(QuestionProfile.MAX_AUDIENCE_CHARS + 1);
        assertThatThrownBy(() -> parse("name: long\naudience: " + audience + "\n"))
                .isInstanceOfSatisfying(QuestionProfileException.Invalid.class,
                        e -> assertThat(e.problems()).singleElement().asString().startsWith("audience: is 1501 characters"));
    }

    @Test
    void rejectsAnEmptyAudienceAndWrongTypes() {
        assertThatThrownBy(() -> parse("""
                name: types
                audience: "   "
                examples: How is this a list?
                """))
                .isInstanceOfSatisfying(QuestionProfileException.Invalid.class, e -> assertThat(e.problems())
                        .containsExactly("audience: must not be empty", "examples: must be a list of questions"));
    }

    @Test
    void rejectsSomethingThatIsNotAMapping() {
        assertThatThrownBy(() -> parse("- just\n- a list\n"))
                .isInstanceOfSatisfying(QuestionProfileException.Invalid.class,
                        e -> assertThat(e.problems()).first().asString().startsWith("the profile must be a mapping"));
    }

    @Test
    void readsJson() {
        QuestionProfile p = parse("""
                {"name": "json", "audience": "Operators.", "examples": ["How is the pump started?"]}
                """);

        assertThat(p.examples()).isEqualTo(List.of("How is the pump started?"));
    }

    private static QuestionProfile parse(String yaml) {
        return QuestionProfileParser.parseYaml(yaml, YAML);
    }
}
