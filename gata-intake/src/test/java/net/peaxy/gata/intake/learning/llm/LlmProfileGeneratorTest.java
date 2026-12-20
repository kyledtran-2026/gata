package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileException;
import net.peaxy.gata.intake.extraction.profile.OutlineAgreement;
import net.peaxy.gata.intake.extraction.profile.ProfileEvaluation;
import net.peaxy.gata.intake.extraction.profile.ProfileScore;
import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.learning.LearningReport;
import net.peaxy.gata.intake.learning.LearningTestProperties;
import net.peaxy.gata.intake.learning.ProfileGenerator.GeneratedProfile;
import net.peaxy.gata.intake.learning.ProfileGenerator.GenerationRequest;
import net.peaxy.gata.intake.learning.ProfileGenerator.TrainingDocument;
import net.peaxy.gata.intake.learning.ProfileScoring;
import net.peaxy.gata.intake.learning.ProposalGenerator;
import net.peaxy.gata.intake.learning.llm.ProfileAnswer.Rule;
import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Offset.offset;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The generator's loop with a stubbed chat model and a stand-in score: each answer's description
 * says what its profile scores ("score 0.8"), and a pattern containing BAD is refused as the parser
 * would refuse it. What is under test is the loop: repairs, rounds, the best round kept, retries,
 * and what is recorded.
 */
class LlmProfileGeneratorTest {

    private static final UUID SESSION = UUID.fromString("0193c0de-1111-7000-8000-000000000001");
    private static final String BASELINE = """
            name: mil-std
            description: score 0.5
            structure:
              headings: []
            """;
    private static final String PROBLEM = "structure.headings[0].pattern: needs a (?<rest>...) group when runIn is true";

    private LlmService llm;
    private final Deque<Object> answers = new ArrayDeque<>();
    private final List<String> messages = new ArrayList<>();

    /** Scores a profile as its description says; refuses one with a BAD pattern. */
    private static final class FakeScoring extends ProfileScoring {
        private final Map<DocumentConventions, Double> scores = new IdentityHashMap<>();

        @Override
        @SuppressWarnings("unchecked")
        public DocumentConventions conventions(Map<String, Object> tree) {
            Map<String, Object> structure = (Map<String, Object>) tree.get("structure");
            List<Object> headings = structure == null ? List.of() : (List<Object>) structure.get("headings");
            if (headings != null && headings.stream().anyMatch(h -> ((Map<String, Object>) h).get("pattern")
                    .toString().contains("BAD"))) {
                throw new ExtractionProfileException.Invalid(List.of(PROBLEM));
            }
            DocumentConventions c = mock(DocumentConventions.class);
            scores.put(c, Double.parseDouble(tree.get("description").toString().replace("score ", "")));
            return c;
        }

        @Override
        public ProfileEvaluation evaluate(ContentList list, DocumentConventions conventions) {
            Section intro = new Section(SectionKind.NUMBERED, "3-1", "INTRODUCTION", 2, false, List.of(), List.of());
            Section root = new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(intro));
            StructuredDocument doc = new StructuredDocument("Brakes", null, "test", root, Map.of(), List.of());
            double score = scores.get(conventions);
            return new ProfileEvaluation(doc, new ProfileScore(1, 1, 1, 100, 1, 1, 0.4, 1, 0, score),
                    OutlineAgreement.NONE);
        }
    }

    private static ProfileAnswer answer(double score, String pattern) {
        return new ProfileAnswer("score " + score, List.of(new Rule("paragraph", "Run-in paragraphs such as \"3-1. INTRODUCTION.\".",
                "NUMBERED", List.of("TITLE", "PARAGRAPH"), pattern, null, 2, true, "", List.of())),
                List.of(), "HEADING", true, null);
    }

    private static ProfileAnswer valid(double score) {
        return answer(score, "^(?<number>\\d{1,2}-(?<parts>\\d{1,3}))\\.?\\s+(?<rest>.+)$");
    }

    private static ProfileAnswer invalid() {
        return answer(0.9, "^BAD(?<number>\\d)");
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        llm = mock(LlmService.class);
        when(llm.chatModel()).thenReturn("qwen3-32b");
        when(llm.withPermit(eq(LlmService.Role.CHAT), any())).thenAnswer(inv -> ((Supplier<Object>) inv.getArgument(1)).get());
        when(llm.chatJsonCompletion(anyString(), anyString(), any(JsonSchema.class), eq(ProfileAnswer.class),
                any(LlmCallOptions.class))).thenAnswer(inv -> {
            messages.add(inv.getArgument(1));
            Object next = answers.removeFirst();
            if (next instanceof RuntimeException e) {
                throw e;
            }
            return new LlmService.Completion<>((ProfileAnswer) next, 4000, 600, 0);
        });
    }

    private LlmProfileGenerator generator() {
        return new LlmProfileGenerator(llm, new FakeScoring(), LearningTestProperties.defaults());
    }

    private static ContentList manual() {
        return new ContentList(List.of(new ContentList.Page(0, List.of(
                new Block.Title(new ElementRef(0, 0, BBox.NONE), RichText.of("CHAPTER 3 BRAKES"), 1),
                new Block.Paragraph(new ElementRef(0, 1, BBox.NONE), RichText.of("3-1. INTRODUCTION. This chapter covers the brakes.")),
                new Block.Paragraph(new ElementRef(0, 2, BBox.NONE), RichText.of("3-2. AIR DRYER. Drain it daily."))))));
    }

    private static GenerationRequest request() {
        return new GenerationRequest(SESSION, 1, List.of(
                new TrainingDocument(UUID.nameUUIDFromBytes("a".getBytes()), "brakes.pdf", manual(), false),
                new TrainingDocument(UUID.nameUUIDFromBytes("b".getBytes()), "axles.pdf", manual(), false)),
                LlmFixtures.chunking(), "mil-std", BASELINE);
    }

    @Test
    void theBestOfTheRoundsIsProposedWithWhatItCost() {
        answers.addAll(List.of(valid(0.6), valid(0.8), valid(0.7)));

        GeneratedProfile p = generator().generate(request(), () -> {
        }).orElseThrow();

        assertThat(p.name()).isEqualTo("llm-0193c0de-g1");
        assertThat(p.searchScore()).isEqualTo(0.8);
        assertThat(p.tree().get("description")).isEqualTo("score 0.8");
        assertThat(p.source()).contains("Round 2 of 3, mean score 0.800 on those samples; the group's best existing "
                + "profile, mil-std, scored 0.500.").contains("# Run-in paragraphs such as");
        assertThat(p.model().model()).isEqualTo("qwen3-32b");
        assertThat(p.model().promptVersion()).isEqualTo(ProfileGenerationPrompt.version());
        assertThat(p.model().promptTokens()).isEqualTo(12_000);
        assertThat(p.model().outputTokens()).isEqualTo(1_800);
        assertThat(p.details().rounds()).extracting(LearningReport.Round::score).containsExactly(0.6, 0.8, 0.7);
        assertThat(p.details().steps()).extracting(LearningReport.Step::move).containsExactly("round 1", "round 2", "round 3");
        assertThat(p.details().steps().get(1).gain()).isCloseTo(0.3, offset(1e-9));
        assertThat(p.details().searchDocuments()).containsExactly("brakes.pdf", "axles.pdf");
    }

    @Test
    void laterRoundsCarryThePreviousProfileItsScoreAndWhatItMissed() {
        answers.addAll(List.of(valid(0.6), valid(0.8), valid(0.7)));

        generator().generate(request(), () -> {
        });

        assertThat(messages.getFirst()).startsWith("The documents: 2 training samples of one family.")
                .contains("The current profile, mil-std:").doesNotContain("Your previous profile");
        assertThat(messages.get(1)).contains("Your previous profile:\n<<<\n")
                .contains("- current profile mil-std: 0.500\n- round 1: 0.600")
                .contains("[missed] PARAGRAPH brakes.pdf p.1 (N-N.): 3-2. AIR DRYER. Drain it daily.");
        assertThat(messages.get(2)).contains("- round 2: 0.800");
    }

    @Test
    void parserProblemsAreSentBackForRepair() {
        answers.addAll(List.of(invalid(), valid(0.6), valid(0.7), valid(0.65)));

        GeneratedProfile p = generator().generate(request(), () -> {
        }).orElseThrow();

        assertThat(messages.get(1)).contains("It is not a valid profile:\n- " + PROBLEM)
                .contains("pattern: '^BAD(?<number>\\d)'");
        assertThat(p.details().rounds().getFirst()).isEqualTo(new LearningReport.Round(1, 0.6, 1, List.of()));
        assertThat(p.searchScore()).isEqualTo(0.7);
    }

    @Test
    void aRoundStopsRepairingAtTheLimitAndTheNextRoundStartsAgain() {
        // round 1: three invalid answers (one ask, two repairs); rounds 2 and 3 valid
        answers.addAll(List.of(invalid(), invalid(), invalid(), valid(0.6), valid(0.7)));

        GeneratedProfile p = generator().generate(request(), () -> {
        }).orElseThrow();

        assertThat(p.details().rounds().getFirst()).isEqualTo(new LearningReport.Round(1, null, 2, List.of(PROBLEM)));
        assertThat(messages.get(3)).as("no valid profile yet: the first message again")
                .isEqualTo(messages.getFirst());
        assertThat(p.details().evaluations()).isEqualTo(2);
    }

    @Test
    void noValidProfileInAnyRoundFailsTheGroupWithTheProblems() {
        for (int i = 0; i < 9; i++) {
            answers.add(invalid());
        }

        assertThatThrownBy(() -> generator().generate(request(), () -> {
        })).isInstanceOf(IllegalStateException.class).hasMessageContaining("no valid profile in 3 rounds")
                .hasMessageContaining(PROBLEM);
        assertThat(messages).hasSize(9);
    }

    @Test
    void aCutOffAnswerIsAskedAgainWithAnotherSeed() {
        answers.addAll(List.of(new LlmException.Truncated("cut off at 8192", 8192), valid(0.6), valid(0.7), valid(0.65)));

        GeneratedProfile p = generator().generate(request(), () -> {
        }).orElseThrow();

        ArgumentCaptor<LlmCallOptions> options = ArgumentCaptor.forClass(LlmCallOptions.class);
        verify(llm, times(4)).chatJsonCompletion(anyString(), anyString(), any(JsonSchema.class), eq(ProfileAnswer.class),
                options.capture());
        assertThat(options.getAllValues().getFirst().seed()).isNull();
        assertThat(options.getAllValues().get(1).seed()).isNotNull();
        assertThat(options.getAllValues().get(1).minTemperature()).isEqualTo(LlmProfileGenerator.RETRY_MIN_TEMPERATURE);
        assertThat(options.getAllValues().getFirst().maxTokens()).isEqualTo(8192);
        assertThat(p.model().outputTokens()).as("the cut-off answer's tokens count too").isEqualTo(8192 + 3 * 600);
    }

    @Test
    void anUnavailableServerPassesThrough() {
        answers.add(new LlmException.Unavailable("connection refused", null));

        assertThatThrownBy(() -> generator().generate(request(), () -> {
        })).isInstanceOf(LlmException.Unavailable.class);
    }

    @Test
    void itMakesLlmProposals() {
        assertThat(generator().kind()).isEqualTo(ProposalGenerator.LLM);
        assertThat(generator().version()).isEqualTo(LlmProfileGenerator.VERSION);
    }
}
