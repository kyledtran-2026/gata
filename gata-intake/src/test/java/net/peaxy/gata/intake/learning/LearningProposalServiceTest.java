package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.common.ProfileScope;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileException;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ProfileDetail;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ProfileSummary;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.SaveResult;
import net.peaxy.gata.intake.extraction.profile.ProfileRecommendationService;
import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService;
import net.peaxy.gata.intake.learning.LearningProposalService.AcceptRequest;
import net.peaxy.gata.intake.learning.LearningProposalService.AcceptResult;
import net.peaxy.gata.intake.learning.LearningSessionRepository.ProposalRow;
import net.peaxy.gata.intake.learning.LearningSessionService.ProposalView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LearningProposalServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID SESSION = UUID.fromString("0193c0de-1111-7000-8000-000000000001");
    private static final UUID PROPOSAL = UUID.randomUUID();
    private static final UUID MIL_STD = UUID.randomUUID();
    private static final UUID SAVED = UUID.randomUUID();
    private static final UUID SAMPLE = UUID.randomUUID();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SOURCE = """
            # Induced by learning session 0193c0de, group 1
            name: 'induced-0193c0de-g1'
            description: 'Peterbilt Trucks service manuals'
            structure:
              headings: []
            """;

    private LearningSessionRepository sessions;
    private ExtractionProfileService profiles;
    private ProfileRecommendationService previews;
    private LearningProposalService service;

    @BeforeEach
    void setUp() {
        sessions = mock(LearningSessionRepository.class);
        IngestionRepository ingestion = mock(IngestionRepository.class);
        profiles = mock(ExtractionProfileService.class);
        previews = mock(ProfileRecommendationService.class);
        LearningSessionService sessionService = new LearningSessionService(sessions, ingestion,
                mock(IngestionSettingsRepository.class), mock(IngestionSettingsService.class),
                LearningTestProperties.defaults(), JSON);
        service = new LearningProposalService(sessions, sessionService, ingestion, profiles, previews);
        when(ingestion.findActiveProject(PROJECT))
                .thenReturn(Optional.of(new ProjectRef(PROJECT, CUSTOMER, "peterbilt", "service-manuals")));
        when(sessions.accept(any(), any())).thenReturn(true);
        when(sessions.reject(any())).thenReturn(true);
        sessionIs(LearningStatus.PROPOSED);
    }

    private void sessionIs(LearningStatus status) {
        LearningSession session = new LearningSession(SESSION, PROJECT, LearningSessionKind.EXTRACTION_PROFILE, status,
                ProposalMethod.DETERMINISTIC, null, NOW, NOW, null, status.open() ? null : NOW);
        when(sessions.lock(SESSION)).thenReturn(Optional.of(session));
        when(sessions.find(SESSION)).thenReturn(Optional.of(session));
    }

    private void proposalIs(ProposalGenerator generator, ProposalStatus status) {
        String evidence = JSON.writeValueAsString(new LearningReport.Evidence(List.of(), List.of()));
        when(sessions.proposal(SESSION, PROPOSAL)).thenReturn(Optional.of(new ProposalRow(PROPOSAL, 2, 1, generator,
                status, MIL_STD, 0.9, 0.85, 0.7, 0.72, 0.9, 0.9, List.of(), evidence,
                generator == ProposalGenerator.EXISTING ? null : SOURCE, "induction-1", 7000,
                status == ProposalStatus.ACCEPTED ? SAVED : null, NOW)));
    }

    private static ProfileSummary summary(UUID id, String name, int version) {
        return new ProfileSummary(id, name, version, "Peterbilt Trucks service manuals", ProfileScope.CUSTOMER, CUSTOMER, NOW);
    }

    private void saves(String name, boolean created) {
        when(profiles.create(eq(CUSTOMER), anyString())).thenReturn(new SaveResult(summary(SAVED, name, 1), created));
    }

    // ---------------------------------------------------------------- accept

    @Test
    void acceptingAGeneratedProposalSavesItsYamlAsTheCustomersProfile() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.PROPOSED);
        saves("induced-0193c0de-g1", true);

        AcceptResult r = service.accept(SESSION, PROPOSAL, null);

        verify(profiles).create(CUSTOMER, SOURCE);
        verify(sessions).accept(PROPOSAL, SAVED);
        assertThat(r.created()).isTrue();
        assertThat(r.edited()).isFalse();
        assertThat(r.profile().id()).isEqualTo(SAVED);
    }

    @Test
    void aNameRenamesTheSavedProfileAndKeepsTheComments() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.PROPOSED);
        saves("peterbilt-service", true);

        AcceptResult r = service.accept(SESSION, PROPOSAL, new AcceptRequest("peterbilt-service", null));

        verify(profiles).create(CUSTOMER, SOURCE.replace("name: 'induced-0193c0de-g1'", "name: 'peterbilt-service'"));
        assertThat(r.edited()).isTrue();
    }

    @Test
    void anEditedYamlIsSavedInsteadOfTheProposals() {
        proposalIs(ProposalGenerator.LLM, ProposalStatus.PROPOSED);
        saves("induced-0193c0de-g1", true);
        String edit = SOURCE.replace("headings: []", "headings: []\n  unnumberedTitles: BODY");

        AcceptResult r = service.accept(SESSION, PROPOSAL, new AcceptRequest(null, edit));

        verify(profiles).create(CUSTOMER, edit);
        assertThat(r.edited()).isTrue();
    }

    @Test
    void theSameYamlAgainGivesTheExistingVersion() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.ACCEPTED);
        saves("induced-0193c0de-g1", false);

        AcceptResult r = service.accept(SESSION, PROPOSAL, new AcceptRequest(" ", " "));

        assertThat(r.created()).isFalse();
        assertThat(r.edited()).as("blank fields are left out").isFalse();
        verify(sessions).accept(PROPOSAL, SAVED);
    }

    @Test
    void anExistingProposalIsAcceptedWithoutSaving() {
        proposalIs(ProposalGenerator.EXISTING, ProposalStatus.PROPOSED);
        ProfileRow row = new ProfileRow(MIL_STD, null, "mil-std", 2, "Military manuals", "name: mil-std\n", "0".repeat(64),
                true, NOW);
        when(profiles.requireVisible(MIL_STD, CUSTOMER)).thenReturn(row);
        when(profiles.get(MIL_STD)).thenReturn(new ProfileDetail(new ProfileSummary(MIL_STD, "mil-std", 2,
                "Military manuals", ProfileScope.BUILTIN, null, NOW), "name: mil-std\n"));

        AcceptResult r = service.accept(SESSION, PROPOSAL, null);

        verify(profiles, never()).create(any(), any());
        verify(sessions).accept(PROPOSAL, MIL_STD);
        assertThat(r.created()).isFalse();
        assertThat(r.profile().name()).isEqualTo("mil-std");
    }

    @Test
    void anExistingProposalCannotBeEditedOrRenamed() {
        proposalIs(ProposalGenerator.EXISTING, ProposalStatus.PROPOSED);

        assertThatThrownBy(() -> service.accept(SESSION, PROPOSAL, new AcceptRequest("mine", null)))
                .isInstanceOf(LearningException.Invalid.class);
        assertThatThrownBy(() -> service.accept(SESSION, PROPOSAL, new AcceptRequest(null, "name: x\n")))
                .isInstanceOf(LearningException.Invalid.class);
        verify(sessions, never()).accept(any(), any());
    }

    @Test
    void anInvalidEditIsRefusedWithItsProblemsAndNothingIsMarked() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.PROPOSED);
        when(profiles.create(eq(CUSTOMER), anyString()))
                .thenThrow(new ExtractionProfileException.Invalid(List.of("structure.headings[0].pattern: is required")));

        assertThatThrownBy(() -> service.accept(SESSION, PROPOSAL, new AcceptRequest(null, "name: x\n")))
                .isInstanceOf(ExtractionProfileException.Invalid.class);
        verify(sessions, never()).accept(any(), any());
    }

    @Test
    void aSupersededProposalIsRefused() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.SUPERSEDED);

        assertThatThrownBy(() -> service.accept(SESSION, PROPOSAL, null)).isInstanceOf(LearningException.Conflict.class);
        assertThatThrownBy(() -> service.reject(SESSION, PROPOSAL)).isInstanceOf(LearningException.Conflict.class);
        verify(profiles, never()).create(any(), any());
    }

    @Test
    void decisionsWaitForAnAnalysisAndEndWithTheSession() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.PROPOSED);

        sessionIs(LearningStatus.ANALYZING);
        assertThatThrownBy(() -> service.accept(SESSION, PROPOSAL, null)).isInstanceOf(LearningException.NotReady.class);
        sessionIs(LearningStatus.APPLIED);
        assertThatThrownBy(() -> service.reject(SESSION, PROPOSAL)).isInstanceOf(LearningException.Conflict.class);
    }

    @Test
    void anUnknownProposalIsNotFound() {
        when(sessions.proposal(SESSION, PROPOSAL)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(SESSION, PROPOSAL)).isInstanceOf(LearningException.NotFound.class);
        assertThatThrownBy(() -> service.accept(SESSION, PROPOSAL, null)).isInstanceOf(LearningException.NotFound.class);
    }

    // ---------------------------------------------------------------- reject, read, preview

    @Test
    void rejectingTakesBackAnAcceptance() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.ACCEPTED);

        ProposalView v = service.reject(SESSION, PROPOSAL);

        verify(sessions).reject(PROPOSAL);
        assertThat(v.id()).isEqualTo(PROPOSAL);
    }

    @Test
    void aProposalReadsBackWithItsYaml() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.PROPOSED);

        ProposalView v = service.get(SESSION, PROPOSAL);

        assertThat(v.source()).isEqualTo(SOURCE);
        assertThat(v.generator()).isEqualTo(ProposalGenerator.DETERMINISTIC);
    }

    private void sampleIs(UUID documentId) {
        when(sessions.samples(SESSION)).thenReturn(List.of(new LearningSample(documentId, "brakes.pdf", UUID.randomUUID(),
                SampleState.PARSED, SampleRole.HOLDOUT, 1, null, null, NOW)));
    }

    @Test
    void thePreviewUsesTheProposalsYamlOnASampleOfTheSession() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.PROPOSED);
        sampleIs(SAMPLE);

        service.preview(SESSION, PROPOSAL, SAMPLE);

        verify(previews).previewDraft(SAMPLE, SOURCE);
    }

    @Test
    void anExistingProposalIsPreviewedWithItsStoredProfile() {
        proposalIs(ProposalGenerator.EXISTING, ProposalStatus.PROPOSED);
        sampleIs(SAMPLE);
        when(profiles.requireVisible(MIL_STD, CUSTOMER)).thenReturn(new ProfileRow(MIL_STD, null, "mil-std", 2, "",
                "name: mil-std\n", "0".repeat(64), true, NOW));

        service.preview(SESSION, PROPOSAL, SAMPLE);

        verify(previews).previewDraft(SAMPLE, "name: mil-std\n");
    }

    @Test
    void aDocumentOutsideTheSessionIsNotPreviewed() {
        proposalIs(ProposalGenerator.DETERMINISTIC, ProposalStatus.PROPOSED);
        sampleIs(UUID.randomUUID());

        assertThatThrownBy(() -> service.preview(SESSION, PROPOSAL, SAMPLE)).isInstanceOf(LearningException.Invalid.class);
        verify(previews, never()).previewDraft(any(), any());
    }
}
