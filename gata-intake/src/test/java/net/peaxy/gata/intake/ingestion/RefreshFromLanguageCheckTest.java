package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.ingestion.RunRefreshRepository.RunState;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A document that failed the language check goes on from there once its project's language is
 * corrected, without parsing again. {@code RunLanguageTest} covers that a refresh takes the language.
 */
class RefreshFromLanguageCheckTest {

    private static final List<Step> PDF = List.of(Step.UPLOAD, Step.PARSE_MINERU, Step.REREAD_TEXT, Step.CHECK_LANGUAGE,
            Step.DESCRIBE_IMAGES, Step.CHUNK, Step.EMBED, Step.COMPLETED);

    private final RunRefreshRepository refreshes = mock(RunRefreshRepository.class);
    private final RunRefreshService service = new RunRefreshService(refreshes, mock(IngestionService.class),
            mock(IngestionRepository.class));

    @Test
    void aFailedCheckCanBeRefreshed() {
        UUID run = UUID.randomUUID();
        when(refreshes.state(run)).thenReturn(Optional.of(new RunState(PDF, PDF, "FAILED")));
        when(refreshes.request(run, Step.CHECK_LANGUAGE, Refresh.Mode.STALE)).thenReturn(true);

        service.refresh(run, Step.CHECK_LANGUAGE, Refresh.Mode.STALE);

        verify(refreshes).request(run, Step.CHECK_LANGUAGE, Refresh.Mode.STALE);
    }

    @Test
    void theStepsBeforeItAreStillRefused() {
        for (Step parsing : List.of(Step.PARSE_MINERU, Step.REREAD_TEXT, Step.PARSE_AUTHORED)) {
            assertThatThrownBy(() -> service.refresh(UUID.randomUUID(), parsing, Refresh.Mode.STALE))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }
}
