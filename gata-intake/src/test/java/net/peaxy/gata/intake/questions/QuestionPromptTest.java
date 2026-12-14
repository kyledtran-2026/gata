package net.peaxy.gata.intake.questions;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.questions.profile.QuestionProfile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionPromptTest {

    private static final QuestionProfile OPERATORS = new QuestionProfile("p", "", "Plant operators.", List.of());

    @Test
    void placesTheAudienceBeforeTheRules() {
        String prompt = QuestionPrompt.system(OPERATORS);

        assertThat(prompt).contains("Who asks, and what they ask about:\nPlant operators.\n\nRules:");
    }

    @Test
    void addsExamplesOnlyWhenThereAreAny() {
        String without = QuestionPrompt.system(OPERATORS);
        String with = QuestionPrompt.system(new QuestionProfile("p", "", "Operators.",
                List.of("How is the pump started?", "What is the relief setting?")));

        assertThat(without).doesNotContain("Examples").endsWith("does not support more.\n");
        assertThat(with).endsWith("""
                does not support more.

                Examples of how these people word questions (about other passages; do not copy them):
                - How is the pump started?
                - What is the relief setting?
                """);
    }

    @Test
    void keepsPercentSignsInProfileTextLiteral() {
        String prompt = QuestionPrompt.system(new QuestionProfile("p", "", "Engineers who ask about 50% duty cycles.",
                List.of("What happens at 100%s load?")));

        assertThat(prompt).contains("50% duty cycles").contains("- What happens at 100%s load?");
    }

    @Test
    void theUserPromptCarriesHeaderKindTextAndCount() {
        String user = QuestionPrompt.user("SG818 Platform Maintenance Manual\nCHAPTER 6 > 6-4.3 PME Installation",
                ChunkKind.FIGURE, "  Figure 6-3. PME hinge.  ", 7);

        assertThat(user).isEqualTo("""
                Where the passage comes from:
                SG818 Platform Maintenance Manual
                CHAPTER 6 > 6-4.3 PME Installation

                Content: a figure: its caption and a description of the image

                Passage:
                <<<
                Figure 6-3. PME hinge.
                >>>

                Write up to 7 questions that this passage answers.
                """);
    }

    @Test
    void aMissingHeaderIsSaid() {
        assertThat(QuestionPrompt.user("", ChunkKind.TEXT, "Torque to 45 in-lb.", 3))
                .startsWith("Where the passage comes from:\n(not given)\n");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSchemaStopsTheListAtTheCount() {
        Map<String, Object> props = (Map<String, Object>) QuestionPrompt.schema(5).schema().get("properties");
        Map<String, Object> questions = (Map<String, Object>) props.get("questions");

        assertThat(questions).containsEntry("maxItems", 5).containsEntry("minItems", 1);
        assertThat(QuestionPrompt.schema(null).schema().toString()).doesNotContain("maxItems");
    }

    @Test
    void theVersionFollowsTheAudienceButNotTheCount() {
        QuestionProfile lawyers = new QuestionProfile("p", "", "Attorneys.", List.of());
        QuestionProfile withExample = new QuestionProfile("p", "", "Plant operators.", List.of("How is it started?"));
        QuestionProfile renamed = new QuestionProfile("other-name", "another description", "Plant operators.", List.of());

        assertThat(QuestionPrompt.version(OPERATORS))
                .isNotEqualTo(QuestionPrompt.version(lawyers))
                .isNotEqualTo(QuestionPrompt.version(withExample))
                // Name and description are labels; only what the model is told counts.
                .isEqualTo(QuestionPrompt.version(renamed))
                .hasSize(12);
    }

    @Test
    void everyKindIsDescribedInWords() {
        for (ChunkKind kind : ChunkKind.values()) {
            assertThat(QuestionPrompt.describe(kind)).doesNotContain("_").isNotBlank();
        }
    }
}
