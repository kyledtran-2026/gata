package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.Settings;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.learning.LearningSessionService.ApplyRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.CloseResult;
import net.peaxy.gata.intake.learning.LearningSessionService.SampleCounts;
import net.peaxy.gata.intake.learning.LearningSessionService.SamplesRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.SessionView;
import net.peaxy.gata.intake.learning.LearningSessionService.StartRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The session owns the hold: set at start, cleared at apply and cancel, and a closed session
 * refuses changes. The SQL behind the repository (the open-session index, sample states) was run
 * against Postgres when V1_12 was written.
 */
class LearningSessionServiceTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");

    private LearningSessionRepository sessions;
    private IngestionRepository ingestion;
    private IngestionSettingsRepository settings;
    private IngestionSettingsService settingsService;
    private LearningSessionService service;

    @BeforeEach
    void setUp() {
        sessions = mock(LearningSessionRepository.class);
        ingestion = mock(IngestionRepository.class);
        settings = mock(IngestionSettingsRepository.class);
        settingsService = mock(IngestionSettingsService.class);
        service = new LearningSessionService(sessions, ingestion, settings, settingsService);
        when(ingestion.findActiveProject(PROJECT))
                .thenReturn(Optional.of(new ProjectRef(PROJECT, CUSTOMER, "customer", "project")));
        when(sessions.samples(SESSION)).thenReturn(List.of());
    }

    private void sessionIs(LearningStatus status) {
        LearningSession session = new LearningSession(SESSION, PROJECT, LearningSessionKind.EXTRACTION_PROFILE, status,
                ProposalMethod.DETERMINISTIC, null, NOW, NOW, null, status.open() ? null : NOW);
        when(sessions.lock(SESSION)).thenReturn(Optional.of(session));
        when(sessions.find(SESSION)).thenReturn(Optional.of(session));
        when(sessions.transition(eq(SESSION), eq(status), any(), any())).thenReturn(true);
    }

    // ---------------------------------------------------------------- start

    @Test
    void startingOpensTheSessionAndHoldsAfterParsing() {
        when(sessions.insertOpen(PROJECT, LearningSessionKind.EXTRACTION_PROFILE, ProposalMethod.BOTH))
                .thenReturn(Optional.of(SESSION));
        sessionIs(LearningStatus.COLLECTING);

        SessionView view = service.start(PROJECT, new StartRequest(ProposalMethod.BOTH));

        assertThat(view.session().id()).isEqualTo(SESSION);
        verify(settings).saveHold(PROJECT, Step.PARSE_MINERU);
    }

    @Test
    void aStartWithoutAMethodIsDeterministic() {
        when(sessions.insertOpen(any(), any(), any())).thenReturn(Optional.of(SESSION));
        sessionIs(LearningStatus.COLLECTING);

        service.start(PROJECT, null);

        verify(sessions).insertOpen(PROJECT, LearningSessionKind.EXTRACTION_PROFILE, ProposalMethod.DETERMINISTIC);
    }

    @Test
    void aSecondOpenSessionIsRefusedAndTheHoldIsLeftAlone() {
        when(sessions.insertOpen(any(), any(), any())).thenReturn(Optional.empty());
        sessionIs(LearningStatus.PROPOSED);
        Optional<LearningSession> open = sessions.find(SESSION);
        when(sessions.findOpen(PROJECT)).thenReturn(open);

        assertThatThrownBy(() -> service.start(PROJECT, null))
                .isInstanceOf(LearningException.Conflict.class)
                .hasMessageContaining(SESSION.toString())
                .hasMessageContaining("PROPOSED");
        verify(settings, never()).saveHold(any(), any());
    }

    @Test
    void anUnknownProjectIsNotFound() {
        UUID other = UUID.randomUUID();
        when(ingestion.findActiveProject(other)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.start(other, null)).isInstanceOf(LearningException.NotFound.class);
        verify(sessions, never()).insertOpen(any(), any(), any());
    }

    // ---------------------------------------------------------------- samples

    @Test
    void documentsOfTheProjectBecomeSamplesOnce() {
        sessionIs(LearningStatus.COLLECTING);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        when(sessions.notInProject(PROJECT, List.of(a, b))).thenReturn(List.of());

        service.addSamples(SESSION, new SamplesRequest(List.of(a, b, a)));

        verify(sessions).addSample(SESSION, a, true);
        verify(sessions).addSample(SESSION, b, true);
    }

    @Test
    void aDocumentOfAnotherProjectIsRefusedAndNothingIsAdded() {
        sessionIs(LearningStatus.COLLECTING);
        UUID foreign = UUID.randomUUID();
        when(sessions.notInProject(eq(PROJECT), anyList())).thenReturn(List.of(foreign));

        assertThatThrownBy(() -> service.addSamples(SESSION, new SamplesRequest(List.of(UUID.randomUUID(), foreign))))
                .isInstanceOf(LearningException.Invalid.class)
                .hasMessageContaining(foreign.toString());
        verify(sessions, never()).addSample(any(), any(), anyBoolean());
    }

    @Test
    void anEmptyOrNullListIsInvalid() {
        sessionIs(LearningStatus.COLLECTING);
        assertThatThrownBy(() -> service.addSamples(SESSION, new SamplesRequest(List.of())))
                .isInstanceOf(LearningException.Invalid.class);
        assertThatThrownBy(() -> service.addSamples(SESSION, new SamplesRequest(null)))
                .isInstanceOf(LearningException.Invalid.class);
        assertThatThrownBy(() -> service.addSamples(SESSION, new SamplesRequest(Arrays.asList(UUID.randomUUID(), null))))
                .isInstanceOf(LearningException.Invalid.class);
    }

    @Test
    void excludingADocumentThatIsNotASampleIsNotFound() {
        sessionIs(LearningStatus.COLLECTING);
        UUID document = UUID.randomUUID();
        when(sessions.exclude(SESSION, document, SampleExclusion.EXCLUDED_BY_USER)).thenReturn(false);

        assertThatThrownBy(() -> service.excludeSample(SESSION, document)).isInstanceOf(LearningException.NotFound.class);
    }

    @Test
    void samplesAreCountedByState() {
        List<LearningSample> samples = List.of(sample(SampleState.PARSED), sample(SampleState.PARSED),
                sample(SampleState.WAITING), sample(SampleState.FAILED), sample(SampleState.EXCLUDED));

        assertThat(SampleCounts.of(samples)).isEqualTo(new SampleCounts(1, 2, 1, 1));
    }

    // ---------------------------------------------------------------- apply and cancel

    @Test
    void applyingSetsTheCandidatesClearsTheHoldAndReleasesTheRuns() {
        sessionIs(LearningStatus.PROPOSED);
        List<UUID> profiles = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(settingsService.checkedCandidates(CUSTOMER, profiles)).thenReturn(profiles);
        when(ingestion.releaseProject(PROJECT)).thenReturn(12);

        CloseResult result = service.apply(SESSION, new ApplyRequest(profiles));

        verify(sessions).transition(SESSION, LearningStatus.PROPOSED, LearningStatus.APPLIED, null);
        verify(settings).save(PROJECT, new Settings(null, profiles));
        assertThat(result.runsReleased()).isEqualTo(12);
    }

    @Test
    void applyingWithoutProfilesIsInvalid() {
        sessionIs(LearningStatus.COLLECTING);

        assertThatThrownBy(() -> service.apply(SESSION, new ApplyRequest(List.of())))
                .isInstanceOf(LearningException.Invalid.class);
        verify(settings, never()).save(any(), any());
    }

    @Test
    void applyingDuringAnalysisIsNotReady() {
        sessionIs(LearningStatus.ANALYZING);

        assertThatThrownBy(() -> service.apply(SESSION, new ApplyRequest(List.of(UUID.randomUUID()))))
                .isInstanceOf(LearningException.NotReady.class);
        verify(settings, never()).save(any(), any());
        verify(ingestion, never()).releaseProject(any());
    }

    @Test
    void cancellingClearsTheHoldAndReleasesByDefault() {
        sessionIs(LearningStatus.COLLECTING);
        when(ingestion.releaseProject(PROJECT)).thenReturn(4);

        CloseResult result = service.cancel(SESSION, true);

        verify(sessions).transition(SESSION, LearningStatus.COLLECTING, LearningStatus.CANCELLED, null);
        verify(settings).saveHold(PROJECT, null);
        assertThat(result.runsReleased()).isEqualTo(4);
    }

    @Test
    void cancellingWithoutReleaseLeavesTheRunsHeld() {
        sessionIs(LearningStatus.COLLECTING);

        CloseResult result = service.cancel(SESSION, false);

        verify(settings).saveHold(PROJECT, null);
        verify(ingestion, never()).releaseProject(any());
        assertThat(result.runsReleased()).isZero();
    }

    @Test
    void aClosedSessionRefusesChanges() {
        sessionIs(LearningStatus.APPLIED);

        assertThatThrownBy(() -> service.addSamples(SESSION, new SamplesRequest(List.of(UUID.randomUUID()))))
                .isInstanceOf(LearningException.Conflict.class);
        assertThatThrownBy(() -> service.excludeSample(SESSION, UUID.randomUUID()))
                .isInstanceOf(LearningException.Conflict.class);
        assertThatThrownBy(() -> service.cancel(SESSION, true)).isInstanceOf(LearningException.Conflict.class);
        assertThatThrownBy(() -> service.apply(SESSION, new ApplyRequest(List.of(UUID.randomUUID()))))
                .isInstanceOf(LearningException.Conflict.class);
        verify(settings, never()).saveHold(any(), any());
    }

    @Test
    void anUnknownSessionIsNotFound() {
        UUID unknown = UUID.randomUUID();
        when(sessions.lock(unknown)).thenReturn(Optional.empty());
        when(sessions.find(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(unknown)).isInstanceOf(LearningException.NotFound.class);
        assertThatThrownBy(() -> service.cancel(unknown, true)).isInstanceOf(LearningException.NotFound.class);
    }

    private static LearningSample sample(SampleState state) {
        return new LearningSample(UUID.randomUUID(), "a.pdf", UUID.randomUUID(), state, null, null,
                state == SampleState.EXCLUDED ? SampleExclusion.IMAGE : null, NOW);
    }
}
