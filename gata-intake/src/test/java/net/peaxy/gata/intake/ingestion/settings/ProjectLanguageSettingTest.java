package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.IngestionService;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.Settings;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.worker.RunQueue;
import net.peaxy.gata.intake.ingestion.worker.ServiceStatusRepository;
import net.peaxy.gata.intake.learning.LearningSession;
import net.peaxy.gata.intake.learning.LearningSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The language in GET and PUT ingestion-settings, from the JSON body to the repository call. The
 * controller and the service are real and the repositories are mocks, so no Spring context or
 * database is needed; {@code RunLanguageTest} covers the SQL and what a run copies.
 */
class ProjectLanguageSettingTest {

    private static final UUID PROJECT = UUID.fromString("0198c0de-0000-7000-8000-000000000001");
    private static final UUID CUSTOMER = UUID.fromString("0198c0de-0000-7000-8000-000000000002");
    private static final UUID SESSION = UUID.fromString("0198c0de-0000-7000-8000-000000000003");
    private static final String URL = "/api/v1/projects/" + PROJECT + "/ingestion-settings";

    private final IngestionSettingsRepository settings = mock(IngestionSettingsRepository.class);
    private final IngestionRepository ingestion = mock(IngestionRepository.class);
    private final LearningSessionRepository learning = mock(LearningSessionRepository.class);
    private MockMvc mvc;

    @BeforeEach
    void anEnglishProjectWithoutHoldOrCandidates() {
        when(ingestion.findActiveProject(PROJECT))
                .thenReturn(Optional.of(new ProjectRef(PROJECT, CUSTOMER, "peterbilt", "service-manuals")));
        when(settings.find(PROJECT)).thenReturn(new Settings(null, List.of()));
        when(settings.language(PROJECT)).thenReturn(ProjectLanguage.ENGLISH);
        when(learning.findOpen(PROJECT)).thenReturn(Optional.empty());
        mvc = MockMvcBuilders.standaloneSetup(new IngestionSettingsController(new IngestionSettingsService(settings,
                ingestion, mock(IngestionService.class), mock(ExtractionProfileService.class), mock(RunQueue.class),
                mock(ServiceStatusRepository.class), learning))).build();
    }

    @Test
    void getAnswersWithTheCode() throws Exception {
        when(settings.language(PROJECT)).thenReturn(ProjectLanguage.FRENCH);

        mvc.perform(get(URL)).andExpect(status().isOk()).andExpect(jsonPath("$.language").value("fr"));
    }

    @Test
    void putSetsTheLanguage() throws Exception {
        when(settings.language(PROJECT)).thenReturn(ProjectLanguage.FRENCH);

        update("""
                {"holdAfterStep": null, "candidateProfileIds": [], "language": "fr"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.language").value("fr"));

        verify(settings).saveLanguage(PROJECT, ProjectLanguage.FRENCH);
    }

    @Test
    void putWithoutALanguageKeepsIt() throws Exception {
        update("""
                {"holdAfterStep": "parse_mineru", "candidateProfileIds": []}""").andExpect(status().isOk());
        update("""
                {"holdAfterStep": "parse_mineru", "candidateProfileIds": [], "language": null}""")
                .andExpect(status().isOk());

        verify(settings, never()).saveLanguage(any(), any());
    }

    @Test
    void anUnknownLanguageIsRefusedAndNothingIsSaved() throws Exception {
        update("""
                {"holdAfterStep": null, "candidateProfileIds": [], "language": "nl"}""")
                .andExpect(status().isBadRequest());

        verify(settings, never()).save(any(), any());
        verify(settings, never()).saveLanguage(any(), any());
    }

    @Test
    void anOpenLearningSessionOwnsTheHoldButNotTheLanguage() throws Exception {
        LearningSession open = mock(LearningSession.class);
        when(open.id()).thenReturn(SESSION);
        when(learning.findOpen(PROJECT)).thenReturn(Optional.of(open));
        when(settings.find(PROJECT)).thenReturn(new Settings(Step.PARSE_AUTHORED, List.of()));

        update("""
                {"holdAfterStep": "parse_authored", "candidateProfileIds": [], "language": "es"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("LEARNING"));

        verify(settings).saveLanguage(PROJECT, ProjectLanguage.SPANISH);
    }

    private ResultActions update(String body) throws Exception {
        return mvc.perform(put(URL)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
