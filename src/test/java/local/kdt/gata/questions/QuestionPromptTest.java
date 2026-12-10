package local.kdt.gata.questions;

import local.kdt.gata.questions.profile.QuestionProfile;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionPromptTest {

    @Test
    void placesTheAudienceBeforeTheRules() {
        String prompt = QuestionPrompt.system(new QuestionProfile("p", "", "Plant operators.", List.of()));

        assertThat(prompt).contains("Who asks, and what they ask about:\nPlant operators.\n\nRules:");
        assertThat(prompt.indexOf("Plant operators.")).isLessThan(prompt.indexOf("Rules:"));
    }

    @Test
    void addsExamplesOnlyWhenThereAreAny() {
        String without = QuestionPrompt.system(new QuestionProfile("p", "", "Operators.", List.of()));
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
        // The profile's text is a format argument, never the format, so "%" cannot break formatting.
        String prompt = QuestionPrompt.system(new QuestionProfile("p", "", "Engineers who ask about 50% duty cycles.",
                List.of("What happens at 100%s load?")));

        assertThat(prompt).contains("50% duty cycles").contains("- What happens at 100%s load?");
    }

    @Test
    void joinsContinuedLinesIntoOneRule() {
        String prompt = QuestionPrompt.system(new QuestionProfile("p", "", "Operators.", List.of()));

        assertThat(prompt).contains("- Every question must be answered by the passage itself. Do not ask about anything "
                + "the passage does not state.\n");
    }
}
