package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.questions.read.StoredQuestionService.SampleRequest;
import net.peaxy.gata.intake.security.web.AccessTestConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static net.peaxy.gata.intake.security.web.TestKeys.MANUALS;
import static net.peaxy.gata.intake.security.web.TestKeys.MANUALS_DOCUMENT;
import static net.peaxy.gata.intake.security.web.TestKeys.MANUALS_RUN;
import static net.peaxy.gata.intake.security.web.TestKeys.PLATFORM_PLAIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * What the HTTP layer adds to {@link StoredQuestionService}: query parameters reaching it as given,
 * the choice between JSON and an evaluation set in YAML, and its exceptions as problem details.
 * Access is AccessMatrixTest's.
 */
@WebMvcTest(controllers = StoredQuestionController.class)
@Import(AccessTestConfig.class)
class StoredQuestionControllerTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    StoredQuestionService service;

    @Test
    void sampleParametersReachTheServiceAsGiven() throws Exception {
        call("/api/v1/projects/" + MANUALS + "/questions/sample?n=10&seed=-7&kinds=TEXT,figure&maxQuestionNo=3"
                + "&distinctChunks=false&documentIds=" + MANUALS_DOCUMENT);

        ArgumentCaptor<SampleRequest> request = ArgumentCaptor.forClass(SampleRequest.class);
        verify(service).sample(eq(MANUALS), request.capture());
        assertThat(request.getValue()).isEqualTo(
                new SampleRequest(10, -7L, List.of("TEXT", "figure"), 3, false, List.of(MANUALS_DOCUMENT)));
    }

    @Test
    void absentParametersReachTheServiceAsNull() throws Exception {
        call("/api/v1/projects/" + MANUALS + "/questions/sample");
        verify(service).sample(MANUALS, new SampleRequest(null, null, null, null, null, null));

        call("/api/v1/documents/" + MANUALS_DOCUMENT + "/questions");
        verify(service).page(MANUALS_DOCUMENT, null, null, null);
    }

    @Test
    void pageAndSummaryParametersReachTheService() throws Exception {
        call("/api/v1/documents/" + MANUALS_DOCUMENT + "/questions?runId=" + MANUALS_RUN + "&after=abc&limit=25");
        verify(service).page(MANUALS_DOCUMENT, MANUALS_RUN, "abc", 25);

        call("/api/v1/documents/" + MANUALS_DOCUMENT + "/questions/summary?runId=" + MANUALS_RUN);
        verify(service).summary(MANUALS_DOCUMENT, MANUALS_RUN);
    }

    @Test
    void serviceRefusalsAreProblemDetails() throws Exception {
        when(service.page(any(), any(), any(), any()))
                .thenThrow(new QuestionReadException.Invalid("after is not a cursor this API returned"));
        MockHttpServletResponse invalid = call("/api/v1/documents/" + MANUALS_DOCUMENT + "/questions?after=x");
        assertThat(invalid.getStatus()).isEqualTo(400);
        assertThat(invalid.getContentType()).startsWith("application/problem+json");
        assertThat(invalid.getContentAsString()).contains("after is not a cursor this API returned");

        when(service.summary(any(), any()))
                .thenThrow(new QuestionReadException.NotFound("Document " + MANUALS_DOCUMENT + " has no completed run yet"));
        MockHttpServletResponse notFound = call("/api/v1/documents/" + MANUALS_DOCUMENT + "/questions/summary");
        assertThat(notFound.getStatus()).isEqualTo(404);
        assertThat(notFound.getContentAsString()).contains("has no completed run yet");
    }

    @Test
    void aDocumentIdThatIsNotAUuidIsABadRequest() throws Exception {
        assertThat(call("/api/v1/projects/" + MANUALS + "/questions/sample?documentIds=" + UUID.randomUUID() + ",nope")
                .getStatus()).isEqualTo(400);
        verifyNoInteractions(service);
    }

    @Test
    void formatEvaluationAnswersTheSampleAsYaml() throws Exception {
        when(service.sample(eq(MANUALS), any())).thenReturn(new QuestionSample(MANUALS, 42, 10, 20, true, List.of(),
                List.of(), 1, List.of(question())));

        MockHttpServletResponse response = call("/api/v1/projects/" + MANUALS
                + "/questions/sample?n=10&seed=42&format=evaluation");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("application/yaml");
        assertThat(response.getContentAsString()).startsWith("# GATA question sample of project " + MANUALS)
                .contains("questions:");
        verify(service).sample(MANUALS, new SampleRequest(10, 42L, null, null, null, null));
    }

    @Test
    void formatEvaluationAnswersAPageWithItsNextCursorInAHeader() throws Exception {
        when(service.page(MANUALS_DOCUMENT, null, null, 1)).thenReturn(new QuestionPage(MANUALS_DOCUMENT, MANUALS,
                MANUALS_RUN, true, List.of(question()), "djE6next"));

        MockHttpServletResponse response = call("/api/v1/documents/" + MANUALS_DOCUMENT
                + "/questions?limit=1&format=evaluation");

        assertThat(response.getContentType()).startsWith("application/yaml");
        assertThat(response.getHeader(StoredQuestionController.NEXT_CURSOR_HEADER)).isEqualTo("djE6next");
        assertThat(response.getContentAsString()).contains("# next page: after=djE6next");
    }

    @Test
    void theLastEvaluationPageHasNoCursorHeader() throws Exception {
        when(service.page(MANUALS_DOCUMENT, null, null, null)).thenReturn(new QuestionPage(MANUALS_DOCUMENT, MANUALS,
                MANUALS_RUN, true, List.of(question()), null));

        MockHttpServletResponse response = call("/api/v1/documents/" + MANUALS_DOCUMENT + "/questions?format=evaluation");

        assertThat(response.getHeader(StoredQuestionController.NEXT_CURSOR_HEADER)).isNull();
        assertThat(response.getContentAsString()).contains("# last page");
    }

    @Test
    void anEvaluationPageHoldsAtMostWhatTheEvaluatorTakes() throws Exception {
        MockHttpServletResponse response = call("/api/v1/documents/" + MANUALS_DOCUMENT
                + "/questions?limit=1001&format=evaluation");

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("limit must be at most 1000 with format=evaluation");
        verifyNoInteractions(service);
    }

    @Test
    void jsonIsTheDefaultAndOtherFormatsAreRefused() throws Exception {
        assertThat(call("/api/v1/documents/" + MANUALS_DOCUMENT + "/questions?format=json").getStatus()).isEqualTo(200);

        MockHttpServletResponse xml = call("/api/v1/projects/" + MANUALS + "/questions/sample?format=xml");
        assertThat(xml.getStatus()).isEqualTo(400);
        assertThat(xml.getContentAsString()).contains("format must be json or evaluation, not xml");
        verify(service, never()).sample(any(), any());
    }

    private static StoredQuestion question() {
        return new StoredQuestion(UUID.randomUUID(), MANUALS_DOCUMENT, "Peterbilt-579-Service.pdf", 3, ChunkKind.TEXT,
                "CHAPTER 6 > 6-4", List.of("6-11"), 1, "What torque is applied to the drain plug?", "gemma-test", "v-test");
    }

    private MockHttpServletResponse call(String path) throws Exception {
        return mvc.perform(get(path).header("X-API-Key", PLATFORM_PLAIN)).andReturn().getResponse();
    }
}
