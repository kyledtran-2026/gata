package net.peaxy.gata.intake.questions;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.LlmService.Completion;
import net.peaxy.gata.intake.questions.profile.QuestionProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QuestionGeneratorTest {

    private static final QuestionProfile PROFILE = new QuestionProfile("t", "", "Technicians.", List.of());
    private static final QuestionGenerator.Input INPUT = new QuestionGenerator.Input("Manual\nCHAPTER 6",
            ChunkKind.TEXT, "BYPASS DN OT, NOFLY, DN TRV LIM. When the platform has reached an overtravel condition ...");

    private final LlmService llm = mock(LlmService.class);
    private final QuestionGenerator generator = new QuestionGenerator(llm, new QuestionProperties("technician", 4096, 3));

    /**
     * LlmService.withPermit holds a server permit around the work; a mock has no permits, so it just runs
     * it. The fields above are set before this runs, so the mock exists.
     */
    @BeforeEach
    void permitRunsTheWork() {
        when(llm.withPermit(any(), any())).thenAnswer(inv -> inv.<Supplier<?>>getArgument(1).get());
    }

    // ---------------------------------------------------------------- cleaning

    @Test
    void cleaningKeepsOrderAndRemovesMarkersRepeatsAndFragments() {
        QuestionGenerator.Cleaned c = QuestionGenerator.clean(Arrays.asList(
                "1. How do I jog the platform clear of a hatch?",
                "  What   login level   is needed for the NOFLY bypass?  ",
                "how do I jog the platform clear of a hatch",       // repeat, other case, no "?"
                "Torque?",                                           // fragment
                null,
                "- Where is the EES Control station bypass available?",
                "Q4: What does BYPASS DN OT do?"), 10);

        assertThat(c.questions()).containsExactly(
                "How do I jog the platform clear of a hatch?",
                "What login level is needed for the NOFLY bypass?",
                "Where is the EES Control station bypass available?",
                "What does BYPASS DN OT do?");
        assertThat(c.dropped()).isEqualTo(3);
    }

    @Test
    void cleaningCutsTheListAtTheLimit() {
        QuestionGenerator.Cleaned c = QuestionGenerator.clean(List.of(
                "What is the first question?", "What is the second question?", "What is the third question?"), 2);

        assertThat(c.questions()).hasSize(2);
        assertThat(c.dropped()).isEqualTo(1);
    }

    @Test
    void numbersThatArePartOfTheQuestionStay() {
        // A marker needs whitespace after it: "1.5 kW", "-40 °C" and "6-4.3" are content.
        assertThat(QuestionGenerator.clean(List.of(
                "6-4.3 covers which PME installation steps?",
                "1.5 kW motors use which breaker size?",
                "-40 °C is the low limit of which sensor?"), 5).questions())
                .containsExactly(
                        "6-4.3 covers which PME installation steps?",
                        "1.5 kW motors use which breaker size?",
                        "-40 °C is the low limit of which sensor?");
    }

    // ---------------------------------------------------------------- calls

    @Test
    void returnsCleanedQuestionsWithTheirCost() {
        answer(new Completion<>(new GeneratedQuestions(List.of("What does BYPASS DN OT do?", "What does BYPASS DN OT do?")),
                900, 350, 1200));

        var outcome = generator.generate(INPUT, PROFILE, 5);

        assertThat(outcome).isInstanceOfSatisfying(QuestionGenerator.Result.class, r -> {
            assertThat(r.questions()).containsExactly("What does BYPASS DN OT do?");
            assertThat(r.dropped()).isEqualTo(1);
            assertThat(r.promptTokens()).isEqualTo(900);
            assertThat(r.outputTokens()).isEqualTo(350);
            assertThat(r.reasoningChars()).isEqualTo(1200);
            assertThat(r.promptVersion()).isEqualTo(QuestionPrompt.version(PROFILE));
        });
    }

    @Test
    void asksForTheCountInPromptAndSchema() {
        answer(new Completion<>(new GeneratedQuestions(List.of("What does BYPASS DN OT do?")), null, null, 0));
        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<JsonSchema> schema = ArgumentCaptor.forClass(JsonSchema.class);

        generator.generate(INPUT, PROFILE, 7);

        verify(llm).chatJsonCompletion(anyString(), user.capture(), schema.capture(), eq(GeneratedQuestions.class),
                any(LlmCallOptions.class));
        assertThat(user.getValue()).contains("Write up to 7 questions");
        assertThat(schema.getValue().schema().toString()).contains("maxItems=7");
    }

    @Test
    void retriesOnceAfterACutOffWithAnotherSeed() {
        when(llm.chatJsonCompletion(anyString(), anyString(), any(), eq(GeneratedQuestions.class), any()))
                .thenThrow(new LlmException.Truncated("cut off", 4096))
                .thenReturn(new Completion<>(new GeneratedQuestions(List.of("What does BYPASS DN OT do?")), null, 300, 0));
        ArgumentCaptor<LlmCallOptions> options = ArgumentCaptor.forClass(LlmCallOptions.class);

        var outcome = generator.generate(INPUT, PROFILE, 5);

        assertThat(outcome).isInstanceOf(QuestionGenerator.Result.class);
        verify(llm, times(2)).chatJsonCompletion(anyString(), anyString(), any(), eq(GeneratedQuestions.class),
                options.capture());
        assertThat(options.getAllValues().get(0).seed()).isNull();
        assertThat(options.getAllValues().get(1).seed()).isNotNull();
        assertThat(options.getAllValues().get(1).minTemperature()).isEqualTo(QuestionGenerator.RETRY_MIN_TEMPERATURE);
    }

    @Test
    void aSecondCutOffIsAFailureNotAnException() {
        when(llm.chatJsonCompletion(anyString(), anyString(), any(), eq(GeneratedQuestions.class), any()))
                .thenThrow(new LlmException.Truncated("cut off", 4096));

        var outcome = generator.generate(INPUT, PROFILE, 5);

        assertThat(outcome).isInstanceOfSatisfying(QuestionGenerator.Failure.class, f -> {
            assertThat(f.error()).contains("also after a retry");
            assertThat(f.outputTokens()).isEqualTo(4096);
        });
    }

    @Test
    void anAnswerWithNothingUsableIsAFailure() {
        answer(new Completion<>(new GeneratedQuestions(List.of("Why?", "  ")), null, 20, 0));

        assertThat(generator.generate(INPUT, PROFILE, 5)).isInstanceOfSatisfying(QuestionGenerator.Failure.class,
                f -> assertThat(f.error()).startsWith("The model returned no usable question"));
    }

    @Test
    void aServerThatIsDownIsThrownSoTheStepCanRetry() {
        when(llm.chatJsonCompletion(anyString(), anyString(), any(), eq(GeneratedQuestions.class), any()))
                .thenThrow(new LlmException.Unavailable("connection refused", null));

        assertThatThrownBy(() -> generator.generate(INPUT, PROFILE, 5)).isInstanceOf(LlmException.Unavailable.class);
    }

    @Test
    void refusesACountOutsideTheRange() {
        assertThatThrownBy(() -> generator.generate(INPUT, PROFILE, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> generator.generate(INPUT, PROFILE, 21)).isInstanceOf(IllegalArgumentException.class);
    }

    private void answer(Completion<GeneratedQuestions> completion) {
        when(llm.chatJsonCompletion(anyString(), anyString(), any(), eq(GeneratedQuestions.class), any()))
                .thenReturn(completion);
    }
}
