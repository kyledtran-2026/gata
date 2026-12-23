package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.IngestionService;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.Settings;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService.SettingsResponse;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService.UpdateRequest;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.worker.RunQueue;
import net.peaxy.gata.intake.ingestion.worker.ServiceStatusRepository;
import net.peaxy.gata.intake.learning.LearningException;
import net.peaxy.gata.intake.learning.LearningSession;
import net.peaxy.gata.intake.learning.LearningSessionKind;
import net.peaxy.gata.intake.learning.LearningSessionRepository;
import net.peaxy.gata.intake.learning.LearningStatus;
import net.peaxy.gata.intake.learning.ProjectMode;
import net.peaxy.gata.intake.learning.ProposalMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** While a learning session is open it owns the project's hold; the settings say so and guard it. */
class IngestionSettingsLearningTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");

    private IngestionSettingsRepository settings;
    private IngestionRepository ingestion;
    private LearningSessionRepository learning;
    private IngestionSettingsService service;

    @BeforeEach
    void setUp() {
        settings = mock(IngestionSettingsRepository.class);
        ingestion = mock(IngestionRepository.class);
        learning = mock(LearningSessionRepository.class);
        service = new IngestionSettingsService(settings, ingestion, mock(IngestionService.class),
                mock(ExtractionProfileService.class), mock(RunQueue.class), mock(ServiceStatusRepository.class), learning);
        when(ingestion.findActiveProject(PROJECT))
                .thenReturn(Optional.of(new ProjectRef(PROJECT, UUID.randomUUID(), "customer", "project")));
        when(settings.find(PROJECT)).thenReturn(new Settings(Step.PARSE_MINERU, List.of()));
        when(settings.language(PROJECT)).thenReturn(ProjectLanguage.DEFAULT); // the repository never answers null
    }

    private void learning() {
        when(learning.findOpen(PROJECT)).thenReturn(Optional.of(new LearningSession(SESSION, PROJECT,
                LearningSessionKind.EXTRACTION_PROFILE, LearningStatus.COLLECTING, ProposalMethod.DETERMINISTIC, null,
                NOW, NOW, null, null)));
    }

    @Test
    void theResponseNamesTheModeAndTheOpenSession() {
        assertThat(service.get(PROJECT).mode()).isEqualTo(ProjectMode.ACTIVE);
        assertThat(service.get(PROJECT).learningSessionId()).isNull();

        learning();
        SettingsResponse response = service.get(PROJECT);
        assertThat(response.mode()).isEqualTo(ProjectMode.LEARNING);
        assertThat(response.learningSessionId()).isEqualTo(SESSION);
    }

    @Test
    void theHoldCannotBeChangedWhileASessionIsOpen() {
        learning();

        assertThatThrownBy(() -> service.update(PROJECT, new UpdateRequest(null, List.of(), null)))
                .isInstanceOf(LearningException.Conflict.class)
                .hasMessageContaining(SESSION.toString());
        assertThatThrownBy(() -> service.update(PROJECT, new UpdateRequest(Step.CHUNK, List.of(), null)))
                .isInstanceOf(LearningException.Conflict.class);
        verify(settings, never()).save(any(), any());
    }

    @Test
    void theCandidatesMayChangeWhileTheHoldStaysTheSame() {
        learning();

        service.update(PROJECT, new UpdateRequest(Step.PARSE_MINERU, List.of(), null));

        verify(settings).save(PROJECT, new Settings(Step.PARSE_MINERU, List.of()));
    }

    @Test
    void withoutASessionTheHoldChangesFreely() {
        service.update(PROJECT, new UpdateRequest(null, List.of(), null));

        verify(settings).save(PROJECT, new Settings(null, List.of()));
    }

    @Test
    void releasingMayNotClearTheHoldWhileASessionIsOpen() {
        learning();

        assertThatThrownBy(() -> service.releaseProject(PROJECT, true)).isInstanceOf(LearningException.Conflict.class);
        verify(settings, never()).saveHold(any(), any());
        verify(ingestion, never()).releaseProject(any());

        service.releaseProject(PROJECT, false);
        verify(ingestion).releaseProject(PROJECT);
    }
}