package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.intake.search.EvaluationSet.Question;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * How {@code excludeOwnQuestion} reaches the question search: the hash of each question's text as
 * searched, or nothing. The search itself is mocked; QuestionHoldoutSqlTest and the Postgres check
 * cover what the hash does there.
 */
class EvaluationHoldoutTest {

    private static final UUID PROJECT = UUID.fromString("0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6b");
    private static final Expect EXPECT = new Expect(List.of("6-11"), null, null, List.of("Peterbilt-579-Service.pdf"));
    /** SHA-256 of the text, as Postgres computes it for gata_chunk_questions.question_sha256. */
    private static final String NON_ASCII = "Wie groß ist das Drehmoment — 35 lb·in?";
    private static final String NON_ASCII_SHA256 = "5244a12d849aa64efe1979346e49ed7258707e954c7c158d39c846dc0392da4c";

    private final SearchService search = mock(SearchService.class);
    private final ChunkSearchRepository repository = mock(ChunkSearchRepository.class);
    private final EvaluationService evaluation = new EvaluationService(search, repository);

    @BeforeEach
    void aSearchThatFindsNothing() {
        when(search.query(anyString(), anyList(), any(), any(), any(), any()))
                .thenReturn(new SearchService.Query("evaluate", List.of(PROJECT), SearchMode.HYBRID, 20, 0.9, 20));
        when(search.candidates(any(), anyDouble(), anyInt())).thenReturn(100);
        when(search.rrfK()).thenReturn(60);
        SearchService.Retrieval empty = new SearchService.Retrieval(null, List.of(), List.of(), List.of(), List.of(),
                List.of());
        // any() matches null too, so this one stub answers with and without the holdout.
        when(search.retrieveAll(anyString(), anyList(), any(), anyInt(), anyCollection(), any()))
                .thenReturn(new SearchService.Retrievals(empty, Map.of()));
        when(repository.details(any())).thenReturn(Map.of());
        when(repository.chunkerVersions(any())).thenReturn(List.of());
    }

    @Test
    void withTheHoldoutEachQuestionIsSearchedWithoutItsOwnText() {
        EvaluationService.EvaluationReport report = evaluation.evaluate(set(true, "  What torque is applied?  ", NON_ASCII));

        verify(search).retrieveAll(eq("What torque is applied?"), anyList(), any(), anyInt(), anyCollection(),
                eq(EvaluationService.holdout("What torque is applied?")));
        verify(search).retrieveAll(eq(NON_ASCII), anyList(), any(), anyInt(), anyCollection(), eq(NON_ASCII_SHA256));
        assertThat(report.context().excludeOwnQuestion()).isTrue();
    }

    @Test
    void withoutItNothingIsHeldOut() {
        EvaluationService.EvaluationReport absent = evaluation.evaluate(set(null, "What torque is applied?"));
        EvaluationService.EvaluationReport off = evaluation.evaluate(set(false, "What torque is applied?"));

        verify(search, times(2)).retrieveAll(eq("What torque is applied?"), anyList(), any(),
                anyInt(), anyCollection(), isNull());
        assertThat(absent.context().excludeOwnQuestion()).isFalse();
        assertThat(off.context().excludeOwnQuestion()).isFalse();
    }

    @Test
    void theHashIsThatOfTheStoredColumn() {
        // gata_chunk_questions_sha_ck: encode(sha256(convert_to(question, 'UTF8')), 'hex').
        assertThat(EvaluationService.holdout(NON_ASCII)).isEqualTo(NON_ASCII_SHA256);
    }

    @Test
    void aSetWithoutTheFieldParsesAsBeforeAndTheSixFieldConstructorHasNoHoldout() {
        EvaluationSet parsed = evaluation.parse("""
                projects: [%s]
                questions:
                  - question: What torque is applied?
                    expect: {pages: ["6-11"]}
                """.formatted(PROJECT));
        assertThat(parsed.excludeOwnQuestion()).isNull();
        assertThat(parsed.holdsOutOwnQuestion()).isFalse();
        assertThat(new EvaluationSet(List.of(PROJECT), null, null, null, null, List.of()).holdsOutOwnQuestion())
                .isFalse();

        assertThat(evaluation.parse("excludeOwnQuestion: true\nquestions: []").holdsOutOwnQuestion()).isTrue();
    }

    private static EvaluationSet set(Boolean holdout, String... questions) {
        List<Question> list = IntStream.range(0, questions.length)
                .mapToObj(i -> new Question("q" + (i + 1), questions[i], null, EXPECT)).toList();
        return new EvaluationSet(List.of(PROJECT), 20, List.of(SearchMode.HYBRID), List.of(0.9), List.of(20), list,
                holdout);
    }
}
