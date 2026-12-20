package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.Settings;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.learning.LearningSessionRepository.Placement;
import net.peaxy.gata.intake.learning.LearningSessionRepository.ProposalRow;
import net.peaxy.gata.intake.learning.LearningSessionService.AnalyzeRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.ApplyRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.CloseResult;
import net.peaxy.gata.intake.learning.LearningSessionService.MoveRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.ReportView;
import net.peaxy.gata.intake.learning.LearningSessionService.SampleCounts;
import net.peaxy.gata.intake.learning.LearningSessionService.SamplesRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.SessionView;
import net.peaxy.gata.intake.learning.LearningSessionService.StartRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The session owns the hold: set at start, cleared at apply and cancel, and a closed session
 * refuses changes. An analysis needs two parsed samples; moving a sample pins it with its new group.
 * The SQL behind the repository was run against Postgres when V1_12 and V1_13 were written.
 */
class LearningSessionServiceTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();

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
        service = new LearningSessionService(sessions, ingestion, settings, settingsService,
                LearningTestProperties.defaults(), JSON);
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
        verify(settings).saveHold(PROJECT, Step.PARSE_AUTHORED);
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
    void applyingCountsTheCompletedDocumentsTheCandidatesChange() {
        sessionIs(LearningStatus.PROPOSED);
        List<UUID> profiles = List.of(UUID.randomUUID());
        when(settingsService.checkedCandidates(CUSTOMER, profiles)).thenReturn(profiles);
        when(sessions.documentsOutsideCandidates(PROJECT, profiles)).thenReturn(37);

        CloseResult result = service.apply(SESSION, new ApplyRequest(profiles));

        assertThat(result.rerun()).isNotNull();
        assertThat(result.rerun().documents()).isEqualTo(37);
        assertThat(result.rerun().suggestions())
                .isEqualTo("/api/v1/projects/" + PROJECT + "/extraction-profiles/rerun-suggestions");
    }

    @Test
    void applyingWithoutAListUsesTheAcceptedProposals() {
        sessionIs(LearningStatus.PROPOSED);
        List<UUID> accepted = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(sessions.acceptedProfiles(SESSION)).thenReturn(accepted);
        when(settingsService.checkedCandidates(CUSTOMER, accepted)).thenReturn(accepted);

        service.apply(SESSION, null);
        service.apply(SESSION, new ApplyRequest(null));

        verify(settings, times(2)).save(PROJECT, new Settings(null, accepted));
    }

    @Test
    void aGivenListWinsOverTheAcceptedProposals() {
        sessionIs(LearningStatus.PROPOSED);
        List<UUID> given = List.of(UUID.randomUUID());
        when(sessions.acceptedProfiles(SESSION)).thenReturn(List.of(UUID.randomUUID()));
        when(settingsService.checkedCandidates(CUSTOMER, given)).thenReturn(given);

        service.apply(SESSION, new ApplyRequest(given));

        verify(settings).save(PROJECT, new Settings(null, given));
        verify(sessions, never()).acceptedProfiles(SESSION);
    }

    @Test
    void aCancelChangesNoCandidatesAndHasNoRerun() {
        sessionIs(LearningStatus.COLLECTING);

        assertThat(service.cancel(SESSION, false).rerun()).isNull();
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

    // ---------------------------------------------------------------- analysis

    private void parsedSamples(int parsed, int waiting) {
        List<LearningSample> samples = new ArrayList<>();
        for (int i = 0; i < parsed; i++) {
            samples.add(sample(SampleState.PARSED));
        }
        for (int i = 0; i < waiting; i++) {
            samples.add(sample(SampleState.WAITING));
        }
        when(sessions.samples(SESSION)).thenReturn(samples);
    }

    @Test
    void anAnalysisNeedsTwoParsedSamples() {
        sessionIs(LearningStatus.COLLECTING);
        parsedSamples(1, 3);

        assertThatThrownBy(() -> service.analyze(SESSION, null))
                .isInstanceOf(LearningException.NotReady.class)
                .hasMessageContaining("1 parsed, 3 still parsing");
        verify(sessions, never()).requestAnalysis(any(), any(), any());
    }

    @Test
    void anAnalysisUsesTheSessionsMethodUnlessTheRequestNamesOne() {
        sessionIs(LearningStatus.COLLECTING);
        parsedSamples(2, 0);
        when(sessions.requestAnalysis(eq(SESSION), eq(LearningStatus.COLLECTING), any())).thenReturn(Optional.of(1));

        service.analyze(SESSION, null);
        service.analyze(SESSION, new AnalyzeRequest(ProposalMethod.LLM));

        verify(sessions).requestAnalysis(SESSION, LearningStatus.COLLECTING, ProposalMethod.DETERMINISTIC);
        verify(sessions).requestAnalysis(SESSION, LearningStatus.COLLECTING, ProposalMethod.LLM);
    }

    @Test
    void aProposedSessionMayBeAnalyzedAgain() {
        sessionIs(LearningStatus.PROPOSED);
        parsedSamples(3, 0);
        when(sessions.requestAnalysis(SESSION, LearningStatus.PROPOSED, ProposalMethod.DETERMINISTIC))
                .thenReturn(Optional.of(2));

        service.analyze(SESSION, null);

        verify(sessions).requestAnalysis(SESSION, LearningStatus.PROPOSED, ProposalMethod.DETERMINISTIC);
    }

    @Test
    void aSecondAnalysisWhileOneRunsIsAConflict() {
        sessionIs(LearningStatus.ANALYZING);
        parsedSamples(5, 0);

        assertThatThrownBy(() -> service.analyze(SESSION, null)).isInstanceOf(LearningException.Conflict.class);
        verify(sessions, never()).requestAnalysis(any(), any(), any());
    }

    // ---------------------------------------------------------------- moving samples

    private static final UUID MOVED = UUID.nameUUIDFromBytes("moved".getBytes());
    private static final UUID A = UUID.nameUUIDFromBytes("a".getBytes());
    private static final UUID B = UUID.nameUUIDFromBytes("b".getBytes());
    private static final UUID C = UUID.nameUUIDFromBytes("c".getBytes());

    @Test
    void aMovedSampleTakesItsNewGroupsPinAndTheGroupHoldsTogether() {
        sessionIs(LearningStatus.PROPOSED);
        when(sessions.placements(SESSION)).thenReturn(List.of(new Placement(MOVED, 2, null),
                new Placement(A, 1, null), new Placement(B, 1, 3), new Placement(C, 1, null)));

        service.moveSample(SESSION, MOVED, new MoveRequest(1));

        verify(sessions).pin(SESSION, List.of(MOVED, A, C), 3);
    }

    @Test
    void aGroupWithoutAPinGetsAFreshOne() {
        sessionIs(LearningStatus.PROPOSED);
        when(sessions.placements(SESSION)).thenReturn(List.of(new Placement(MOVED, 1, null),
                new Placement(A, 2, null), new Placement(B, 3, 4)));

        service.moveSample(SESSION, MOVED, new MoveRequest(2));

        verify(sessions).pin(SESSION, List.of(MOVED, A), 5);
    }

    @Test
    void aNumberNoGroupHasStartsTheSamplesOwnGroup() {
        sessionIs(LearningStatus.PROPOSED);
        when(sessions.placements(SESSION)).thenReturn(List.of(new Placement(MOVED, 1, null), new Placement(A, 1, 2)));

        service.moveSample(SESSION, MOVED, new MoveRequest(9));

        verify(sessions).pin(SESSION, List.of(MOVED), 3);
    }

    @Test
    void nullLetsAnalysisDecideAgain() {
        sessionIs(LearningStatus.COLLECTING);
        when(sessions.placements(SESSION)).thenReturn(List.of(new Placement(MOVED, 1, 2)));

        service.moveSample(SESSION, MOVED, new MoveRequest(null));

        verify(sessions).pin(SESSION, List.of(MOVED), null);
    }

    @Test
    void movesAreRefusedWhenTheyCannotApply() {
        sessionIs(LearningStatus.PROPOSED);
        when(sessions.placements(SESSION)).thenReturn(List.of(new Placement(A, 1, null)));

        assertThatThrownBy(() -> service.moveSample(SESSION, MOVED, new MoveRequest(1)))
                .isInstanceOf(LearningException.NotFound.class);
        assertThatThrownBy(() -> service.moveSample(SESSION, A, new MoveRequest(0)))
                .isInstanceOf(LearningException.Invalid.class);

        sessionIs(LearningStatus.ANALYZING);
        assertThatThrownBy(() -> service.moveSample(SESSION, A, new MoveRequest(1)))
                .isInstanceOf(LearningException.NotReady.class);
        verify(sessions, never()).pin(any(), anyList(), any());
    }

    // ---------------------------------------------------------------- report

    @Test
    void beforeTheFirstAnalysisTheReportIsEmpty() {
        sessionIs(LearningStatus.COLLECTING);
        when(sessions.report(SESSION)).thenReturn(Optional.empty());

        ReportView view = service.report(SESSION);

        assertThat(view.report()).isNull();
        assertThat(view.proposals()).isEmpty();
    }

    @Test
    void theReportAndItsProposalsReadBackFromStoredJson() {
        sessionIs(LearningStatus.PROPOSED);
        UUID profile = UUID.randomUUID();
        LearningReport report = new LearningReport(3, ProposalMethod.BOTH, 4, List.of("a warning"),
                List.of(new LearningReport.SampleRef(B, "late.pdf")),
                List.of(new LearningReport.Excluded(C, "foldout.pdf", SampleExclusion.NO_STRUCTURE)),
                List.of(new LearningReport.Group(1, false,
                        List.of(new LearningReport.Member(A, "main.pdf", SampleRole.TRAIN, null)), profile)),
                List.of(new LearningReport.ProfileRef(profile, "mil-std", 2, true)), 900);
        LearningReport.Evidence evidence = new LearningReport.Evidence(
                List.of(new LearningReport.DocumentScore(A, "main.pdf", SampleRole.TRAIN, 0.8, null)),
                List.of(new LearningReport.RankedProfile(profile, "mil-std", 2, 0.8, null, 0.9)));
        when(sessions.report(SESSION)).thenReturn(Optional.of(JSON.writeValueAsString(report)));
        when(sessions.proposals(SESSION, 3)).thenReturn(List.of(new ProposalRow(UUID.randomUUID(), 3, 1,
                ProposalGenerator.EXISTING, ProposalStatus.PROPOSED, profile, 0.8, null, 0.8, null, 0.9, 0.9,
                List.of(ProposalFlag.UNVALIDATED), JSON.writeValueAsString(evidence), null, "existing-1", 400, null, NOW)));

        ReportView view = service.report(SESSION);

        assertThat(view.report()).isEqualTo(report);
        assertThat(view.proposals()).singleElement().satisfies(p -> {
            assertThat(p.evidence()).isEqualTo(evidence);
            assertThat(p.flags()).containsExactly(ProposalFlag.UNVALIDATED);
            assertThat(p.holdoutScore()).isNull();
            assertThat(p.source()).isNull();
        });
    }

    @Test
    void aGeneratedProposalCarriesItsYamlAndHowItWasFound() {
        sessionIs(LearningStatus.PROPOSED);
        UUID profile = UUID.randomUUID();
        LearningReport report = new LearningReport(3, ProposalMethod.DETERMINISTIC, 1, List.of(), List.of(), List.of(),
                List.of(new LearningReport.Group(1, true,
                        List.of(new LearningReport.Member(A, "main.pdf", SampleRole.TRAIN, null)), profile)),
                List.of(new LearningReport.ProfileRef(profile, "mil-std", 2, true)), 900);
        LearningReport.Evidence evidence = new LearningReport.Evidence(
                List.of(new LearningReport.DocumentScore(A, "main.pdf", SampleRole.TRAIN, 0.9, 0.95)), List.of(),
                new LearningReport.Generation(List.of("main.pdf"), 120, 80, 14, false,
                        List.of(new LearningReport.Step("add chapter-dash", 0.9, 0.3)),
                        List.of(new LearningReport.Dropped("decimal", 2, 0.01, 0.0, "support below 2%")), 7000));
        String yaml = "name: 'induced-0193c0de-g1'\n";
        when(sessions.report(SESSION)).thenReturn(Optional.of(JSON.writeValueAsString(report)));
        when(sessions.proposals(SESSION, 3)).thenReturn(List.of(new ProposalRow(UUID.randomUUID(), 3, 1,
                ProposalGenerator.DETERMINISTIC, ProposalStatus.PROPOSED, profile, 0.9, null, 0.8, null, 0.95, 0.9,
                List.of(ProposalFlag.UNVALIDATED, ProposalFlag.SMALL_GROUP), JSON.writeValueAsString(evidence), yaml,
                "induction-1", 7400, null, NOW)));

        ReportView view = service.report(SESSION);

        assertThat(view.proposals()).singleElement().satisfies(p -> {
            assertThat(p.source()).isEqualTo(yaml);
            assertThat(p.evidence()).isEqualTo(evidence);
            assertThat(p.evidence().generation().steps()).extracting(LearningReport.Step::move)
                    .containsExactly("add chapter-dash");
        });
    }

    private static LearningSample sample(SampleState state) {
        return new LearningSample(UUID.randomUUID(), "a.pdf", UUID.randomUUID(), state, null, null,
                state == SampleState.EXCLUDED ? SampleExclusion.IMAGE : null, null, NOW);
    }
}
