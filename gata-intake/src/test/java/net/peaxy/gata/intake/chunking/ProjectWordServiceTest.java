package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.ProjectWordRepository.WordRow;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectWordServiceTest {

    private static final UUID PROJECT = UUID.fromString("0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6b");

    private final ProjectWordRepository repository = mock(ProjectWordRepository.class);
    private final ProjectWordService service = new ProjectWordService(repository);

    @Test
    void wordsAreStoredInLowerCaseWithoutSurroundingSpace() {
        assertThat(ProjectWordService.word(" Peterbilt ")).isEqualTo("peterbilt");
        assertThat(ProjectWordService.word("STATOR")).isEqualTo("stator");
    }

    @Test
    void anAccentTypedAsASeparateMarkIsTheSameWord() {
        assertThat(ProjectWordService.word("Mache\u0301")).isEqualTo("mach\u00e9");
    }

    @Test
    void onlyLettersThreeToSixtyFourAreWords() {
        for (String bad : new String[]{"ok", "MS51957", "pull-down", "two words", "O'Neil", "", "x".repeat(65)}) {
            assertThatThrownBy(() -> ProjectWordService.word(bad)).as(bad)
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThatThrownBy(() -> ProjectWordService.word(null)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void aBlankNoteIsNoNoteAndALongOneIsRefused() {
        assertThat(ProjectWordService.note("  ")).isNull();
        assertThat(ProjectWordService.note(" truck make ")).isEqualTo("truck make");
        assertThatThrownBy(() -> ProjectWordService.note("x".repeat(ProjectWordService.MAX_NOTE + 1)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void addStoresTheNormalizedWord() {
        when(repository.projectActive(PROJECT)).thenReturn(true);
        WordRow row = new WordRow("peterbilt", "truck make", Instant.EPOCH, Instant.EPOCH);
        when(repository.upsert(PROJECT, "peterbilt", "truck make")).thenReturn(row);
        assertThat(service.add(PROJECT, "Peterbilt", "truck make")).isEqualTo(row);
    }

    @Test
    void anUnknownProjectIsNotFoundBeforeAnythingIsWritten() {
        when(repository.projectActive(PROJECT)).thenReturn(false);
        assertThatThrownBy(() -> service.add(PROJECT, "peterbilt", null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(repository, never()).upsert(any(), anyString(), any());
    }

    @Test
    void deletingAWordTheProjectDoesNotHaveIsNotFound() {
        when(repository.projectActive(PROJECT)).thenReturn(true);
        when(repository.delete(PROJECT, "stator")).thenReturn(false);
        assertThatThrownBy(() -> service.delete(PROJECT, "Stator"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }
}
