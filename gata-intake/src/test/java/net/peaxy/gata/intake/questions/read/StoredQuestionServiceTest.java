package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.questions.read.StoredQuestionRepository.DocumentRef;
import net.peaxy.gata.intake.questions.read.StoredQuestionRepository.PageRows;
import net.peaxy.gata.intake.questions.read.StoredQuestionService.SampleRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The service's rules against a mocked repository; the SQL is StoredQuestionRepositoryTest's. */
class StoredQuestionServiceTest {

    private static final UUID PROJECT = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID DOCUMENT = UUID.fromString("00000000-0000-0000-0000-000000000a1d");
    private static final UUID OTHER_DOCUMENT = UUID.fromString("00000000-0000-0000-0000-000000000a2d");
    private static final UUID ACTIVE_RUN = UUID.fromString("00000000-0000-0000-0000-000000000a11");
    private static final UUID OLDER_RUN = UUID.fromString("00000000-0000-0000-0000-000000000a10");
    private static final long PICKED = 4242L;

    private final StoredQuestionRepository repository = mock(StoredQuestionRepository.class);
    private final StoredQuestionService service = new StoredQuestionService(repository, () -> PICKED);

    @BeforeEach
    void aProjectWithADocument() {
        when(repository.projectActive(PROJECT)).thenReturn(true);
        when(repository.notInProject(eq(PROJECT), anyList())).thenReturn(List.of());
        when(repository.sample(eq(PROJECT), any())).thenReturn(List.of(question(1, 1)));
        when(repository.document(DOCUMENT)).thenReturn(Optional.of(
                new DocumentRef(DOCUMENT, PROJECT, "Peterbilt-579-Service.pdf", ACTIVE_RUN)));
        when(repository.runOfDocument(ACTIVE_RUN, DOCUMENT)).thenReturn(true);
        when(repository.runOfDocument(OLDER_RUN, DOCUMENT)).thenReturn(true);
    }

    // ---------------------------------------------------------------------------------------------
    // Sample
    // ---------------------------------------------------------------------------------------------

    @Test
    void aSampleWithoutParametersTakesTheDefaultsAndSaysWhichSeed() {
        QuestionSample sample = service.sample(PROJECT, new SampleRequest(null, null, null, null, null, null));

        SampleQuery query = sampleQuery();
        assertThat(query).isEqualTo(new SampleQuery(PICKED, 50, Set.of(), 20, true, List.of()));
        assertThat(sample.seed()).isEqualTo(PICKED);
        assertThat(sample.n()).isEqualTo(50);
        assertThat(sample.distinctChunks()).isTrue();
        assertThat(sample.returned()).isEqualTo(1);
    }

    @Test
    void parametersReachTheQueryAndAreEchoed() {
        QuestionSample sample = service.sample(PROJECT, new SampleRequest(10, -7L, List.of("figure", " TEXT ", ""), 3,
                false, List.of(DOCUMENT, DOCUMENT)));

        assertThat(sampleQuery()).isEqualTo(new SampleQuery(-7L, 10, Set.of(ChunkKind.FIGURE, ChunkKind.TEXT), 3, false,
                List.of(DOCUMENT)));
        assertThat(sample.kinds()).as("in enum order").containsExactly(ChunkKind.TEXT, ChunkKind.FIGURE);
        assertThat(sample.documentIds()).containsExactly(DOCUMENT);
    }

    @Test
    void pickedSeedsSurviveAJavaScriptClient() {
        StoredQuestionService real = new StoredQuestionService(repository);
        IntStream.range(0, 2000).forEach(i -> {
            long seed = real.sample(PROJECT, new SampleRequest(1, null, null, null, null, null)).seed();
            assertThat(seed).isBetween(0L, StoredQuestionService.PICKED_SEED_BOUND - 1);
            assertThat((long) (double) seed).as("a double holds it exactly").isEqualTo(seed);
        });
    }

    @Test
    void outOfRangeParametersAreRefusedBeforeAnyRead() {
        assertInvalid(new SampleRequest(0, null, null, null, null, null), "n must be between 1 and 1000");
        assertInvalid(new SampleRequest(1001, null, null, null, null, null), "n must be between 1 and 1000");
        assertInvalid(new SampleRequest(null, null, null, 21, null, null), "maxQuestionNo must be between 1 and 20");
        assertInvalid(new SampleRequest(null, null, List.of("TABLE"), null, null, null), "unknown chunk kind 'TABLE'");
        verifyNoInteractions(repository);
    }

    @Test
    void anUnknownProjectIsNotFound() {
        UUID gone = UUID.randomUUID();
        assertThatThrownBy(() -> service.sample(gone, new SampleRequest(null, null, null, null, null, null)))
                .isInstanceOf(QuestionReadException.NotFound.class)
                .hasMessage("Project " + gone + " not found");
    }

    @Test
    void aDocumentOfAnotherProjectIsRefusedWithoutSampling() {
        UUID stranger = UUID.randomUUID();
        when(repository.notInProject(PROJECT, List.of(DOCUMENT, stranger))).thenReturn(List.of(stranger));

        assertThatThrownBy(() -> service.sample(PROJECT,
                new SampleRequest(null, null, null, null, null, List.of(DOCUMENT, stranger))))
                .isInstanceOf(QuestionReadException.Invalid.class)
                .hasMessageContaining(stranger.toString())
                .hasMessageNotContaining(DOCUMENT.toString());
        verify(repository, never()).sample(any(), any());
    }

    // ---------------------------------------------------------------------------------------------
    // Pages
    // ---------------------------------------------------------------------------------------------

    @Test
    void theFirstPageIsOfTheActiveRunAndHandsOutACursorWhenMoreFollow() {
        when(repository.page(ACTIVE_RUN, QuestionPosition.START, 2))
                .thenReturn(new PageRows(List.of(question(1, 1), question(1, 2)), true));

        QuestionPage page = service.page(DOCUMENT, null, null, 2);

        assertThat(page.runId()).isEqualTo(ACTIVE_RUN);
        assertThat(page.activeRun()).isTrue();
        assertThat(page.next()).isNotNull();
        assertThat(QuestionCursor.decode(page.next()))
                .isEqualTo(new QuestionCursor(ACTIVE_RUN, new QuestionPosition(1, 2)));
    }

    @Test
    void theLastPageHasNoCursor() {
        when(repository.page(ACTIVE_RUN, QuestionPosition.START, 500))
                .thenReturn(new PageRows(List.of(question(1, 1)), false));

        assertThat(service.page(DOCUMENT, null, null, null).next()).isNull();
    }

    @Test
    void aCursorKeepsItsRunAfterAnotherRunBecameActive() {
        // The export began on OLDER_RUN; the document's active run is ACTIVE_RUN by now.
        String after = new QuestionCursor(OLDER_RUN, new QuestionPosition(9, 3)).encode();
        when(repository.page(OLDER_RUN, new QuestionPosition(9, 3), 500))
                .thenReturn(new PageRows(List.of(question(10, 1)), false));

        QuestionPage page = service.page(DOCUMENT, null, after, null);

        assertThat(page.runId()).isEqualTo(OLDER_RUN);
        assertThat(page.activeRun()).isFalse();
    }

    @Test
    void runsAndCursorsMustBelongToTheDocument() {
        UUID foreignRun = UUID.randomUUID();
        assertThatThrownBy(() -> service.page(DOCUMENT, foreignRun, null, null))
                .isInstanceOf(QuestionReadException.Invalid.class)
                .hasMessage("Run " + foreignRun + " is not a run of document " + DOCUMENT);

        String foreignCursor = new QuestionCursor(foreignRun, new QuestionPosition(1, 1)).encode();
        assertThatThrownBy(() -> service.page(DOCUMENT, null, foreignCursor, null))
                .isInstanceOf(QuestionReadException.Invalid.class);

        String olderCursor = new QuestionCursor(OLDER_RUN, new QuestionPosition(1, 1)).encode();
        assertThatThrownBy(() -> service.page(DOCUMENT, ACTIVE_RUN, olderCursor, null))
                .isInstanceOf(QuestionReadException.Invalid.class)
                .hasMessageContaining("leave runId out when paging");
        verify(repository, never()).page(any(), any(), anyInt());
    }

    @Test
    void aDocumentWithoutACompletedRunNeedsARunId() {
        when(repository.document(OTHER_DOCUMENT)).thenReturn(Optional.of(
                new DocumentRef(OTHER_DOCUMENT, PROJECT, "Peterbilt-389-Parts.pdf", null)));

        assertThatThrownBy(() -> service.page(OTHER_DOCUMENT, null, null, null))
                .isInstanceOf(QuestionReadException.NotFound.class)
                .hasMessageContaining("has no completed run yet");
        assertThatThrownBy(() -> service.summary(OTHER_DOCUMENT, null))
                .isInstanceOf(QuestionReadException.NotFound.class);
    }

    @Test
    void anUnknownDocumentAndABadLimitAreRefused() {
        UUID gone = UUID.randomUUID();
        assertThatThrownBy(() -> service.page(gone, null, null, null))
                .isInstanceOf(QuestionReadException.NotFound.class)
                .hasMessage("Document " + gone + " not found");
        assertThatThrownBy(() -> service.page(DOCUMENT, null, null, 2001))
                .isInstanceOf(QuestionReadException.Invalid.class)
                .hasMessage("limit must be between 1 and 2000");
    }

    // ---------------------------------------------------------------------------------------------
    // Summary
    // ---------------------------------------------------------------------------------------------

    @Test
    void theSummaryIsOfTheActiveRunUnlessARunIsNamed() {
        service.summary(DOCUMENT, null);
        verify(repository).summary(DOCUMENT, ACTIVE_RUN, true);

        service.summary(DOCUMENT, OLDER_RUN);
        verify(repository).summary(DOCUMENT, OLDER_RUN, false);
    }

    // ---------------------------------------------------------------------------------------------

    private SampleQuery sampleQuery() {
        ArgumentCaptor<SampleQuery> query = ArgumentCaptor.forClass(SampleQuery.class);
        verify(repository).sample(eq(PROJECT), query.capture());
        return query.getValue();
    }

    private void assertInvalid(SampleRequest request, String message) {
        assertThatThrownBy(() -> service.sample(PROJECT, request))
                .isInstanceOf(QuestionReadException.Invalid.class)
                .hasMessageContaining(message);
    }

    private static StoredQuestion question(int ordinal, int questionNo) {
        return new StoredQuestion(UUID.randomUUID(), DOCUMENT, "Peterbilt-579-Service.pdf", ordinal, ChunkKind.TEXT,
                "CHAPTER 6", List.of("6-11"), questionNo, "What torque is applied?", "gemma-test", "v-test");
    }
}
