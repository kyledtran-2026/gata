package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.questions.read.EvaluationExport;
import net.peaxy.gata.intake.questions.read.QuestionPage;
import net.peaxy.gata.intake.questions.read.QuestionSample;
import net.peaxy.gata.intake.questions.read.StoredQuestion;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.intake.search.EvaluationSet.Question;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An exported set read by the evaluation endpoint's own parser and validation, so a sample or page
 * can be posted to /search/evaluate as it was downloaded. In the search package for
 * {@code EvaluationService.validate} and {@code MAX_QUESTIONS}, which are package-private.
 */
class EvaluationExportRoundTripTest {

    private static final UUID PROJECT = UUID.fromString("0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6b");
    private static final UUID DOCUMENT = UUID.fromString("0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6c");
    private static final UUID CHUNK_A = UUID.fromString("0195f3a1-2b4c-7d8e-9f01-23456789aaaa");
    private static final UUID CHUNK_B = UUID.fromString("0195f3a1-2b4c-7d8e-9f01-23456789bbbb");

    /** parse uses neither collaborator. */
    private final EvaluationService evaluation = new EvaluationService(null, null);

    @Test
    void aSampleIsAValidEvaluationSet() {
        QuestionSample sample = new QuestionSample(PROJECT, 42, 50, 20, false, List.of(), List.of(), 3, List.of(
                question(CHUNK_A, 1, ChunkKind.TEXT, "CHAPTER 6 > 6-4", List.of("6-11")),
                question(CHUNK_A, 2, ChunkKind.TEXT, "CHAPTER 6 > 6-4", List.of("6-11")),
                question(CHUNK_B, 1, ChunkKind.FIGURE, null, List.of())));

        EvaluationSet set = evaluation.parse(EvaluationExport.sample(sample));
        List<Question> questions = EvaluationService.validate(set);

        assertThat(set.projects()).containsExactly(PROJECT);
        assertThat(set.holdsOutOwnQuestion()).as("the holdout is on in every exported set").isTrue();
        assertThat(questions).extracting(Question::id)
                .containsExactly(CHUNK_A + ":1", CHUNK_A + ":2", CHUNK_B + ":1");
        assertThat(questions).extracting(Question::group).containsExactly("TEXT", "TEXT", "FIGURE");
        assertThat(questions.getFirst().expect())
                .isEqualTo(new Expect(List.of("6-11"), List.of(), List.of(), List.of("Peterbilt-579-Service.pdf")));
        assertThat(questions.getLast().expect())
                .as("documents alone is an expectation the evaluator accepts")
                .isEqualTo(new Expect(List.of(), List.of(), List.of(), List.of("Peterbilt-579-Service.pdf")));
    }

    @Test
    void aPageIsAValidEvaluationSet() {
        QuestionPage page = new QuestionPage(DOCUMENT, PROJECT, UUID.randomUUID(), true,
                List.of(question(CHUNK_A, 1, ChunkKind.TABLE_DESCRIPTION, "2.1 Mounting", List.of())), "djE6abc");

        List<Question> questions = EvaluationService.validate(evaluation.parse(EvaluationExport.page(page)));

        assertThat(questions).singleElement().satisfies(q -> {
            assertThat(q.question()).isEqualTo("What torque do the 579 mounting nuts get?");
            assertThat(q.expect().sections()).containsExactly("2.1 Mounting");
        });
    }

    @Test
    void theExportLimitIsTheEvaluatorsLimit() {
        assertThat(EvaluationExport.MAX_QUESTIONS).isEqualTo(EvaluationService.MAX_QUESTIONS);
    }

    private static StoredQuestion question(UUID chunk, int no, ChunkKind kind, String section, List<String> pages) {
        return new StoredQuestion(chunk, DOCUMENT, "Peterbilt-579-Service.pdf", 4, kind, section, pages, no,
                "What torque do the 579 mounting nuts get?", "gemma-test", "v-test");
    }
}
