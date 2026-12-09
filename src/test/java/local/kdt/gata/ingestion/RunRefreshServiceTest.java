package local.kdt.gata.ingestion;

import local.kdt.gata.ingestion.RunRefreshRepository.RunState;
import local.kdt.gata.ingestion.step.Refresh;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunRefreshServiceTest {

    private static final UUID RUN = UUID.fromString("01a252ae-f1a0-7e22-bfff-937b5894bcd1");
    /** A run created before step 26 existed. */
    private static final List<Integer> OLD = List.of(10, 20, 25, 27, 30, 50, 60, 70, 100);
    private static final List<Integer> CURRENT = List.of(10, 20, 25, 26, 27, 30, 50, 60, 70, 100);

    private final RunRefreshRepository refreshes = mock(RunRefreshRepository.class);
    private final IngestionService ingestion = mock(IngestionService.class);
    private final RunRefreshService service = new RunRefreshService(refreshes, ingestion);

    @Test
    void refreshCanStartAtAStepAddedAfterTheRunWasCreated() {
        when(refreshes.state(RUN)).thenReturn(Optional.of(new RunState(OLD, CURRENT, "DONE")));
        when(refreshes.request(RUN, 26, Refresh.Mode.STALE)).thenReturn(true);

        service.refresh(RUN, 26, Refresh.Mode.STALE);

        verify(refreshes).request(RUN, 26, Refresh.Mode.STALE);
        verify(ingestion).runStatus(RUN);
    }

    @Test
    void stepOutsideTheCurrentListIsRejected() {
        when(refreshes.state(RUN)).thenReturn(Optional.of(new RunState(OLD, CURRENT, "DONE")));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.refresh(RUN, 40, Refresh.Mode.STALE));

        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        verify(refreshes, never()).request(any(), anyInt(), any());
    }

    @Test
    void runInProgressIsAConflict() {
        when(refreshes.state(RUN)).thenReturn(Optional.of(new RunState(OLD, CURRENT, "RUNNING")));
        when(refreshes.request(RUN, 26, Refresh.Mode.FAILED)).thenReturn(false);

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.refresh(RUN, 26, Refresh.Mode.FAILED));

        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
    }

    @Test
    void addedAndRemovedSteps() {
        RunState state = new RunState(List.of(10, 20, 30, 40, 100), List.of(10, 20, 26, 27, 30, 100), "DONE");

        assertEquals(List.of(26, 27), state.added());
        assertEquals(List.of(40), state.removed());
    }
}
