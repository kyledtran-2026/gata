package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.chunking.ProjectWordController;
import net.peaxy.gata.intake.chunking.ProjectWordService;
import net.peaxy.gata.intake.ingestion.status.PipelineStatusController;
import net.peaxy.gata.intake.ingestion.status.PipelineStatusService;
import net.peaxy.gata.intake.questions.profile.QuestionProfileController;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService;
import net.peaxy.gata.intake.questions.read.StoredQuestionController;
import net.peaxy.gata.intake.questions.read.StoredQuestionService;
import net.peaxy.gata.intake.security.keys.ApiKeyController;
import net.peaxy.gata.intake.security.keys.ApiKeyService;
import net.peaxy.gata.intake.security.keys.KeyInfoController;
import net.peaxy.gata.intake.tenant.CustomerController;
import net.peaxy.gata.intake.tenant.CustomerService;
import net.peaxy.gata.intake.tenant.ProjectController;
import net.peaxy.gata.intake.tenant.ProjectService;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.LinkedHashMap;
import java.util.Map;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The access table of docs/intake/key-management-plan.md through HTTP: one endpoint per annotation
 * shape, called with every kind of key, through the real filter chain, interceptor and exception
 * handlers. Services are mocks, so a 2xx means the request reached the handler and nothing more.
 *
 * <p>Documents are covered by the stored-question endpoints, which take READ on a project or a
 * document; a document resolves to its project as a run does.
 *
 * <p>What each status proves: 404 for another customer's resource and for a sibling project, 403 for
 * a READ key on a WRITE operation, for a project key on a customer-key operation and for a stored key
 * on a platform endpoint, and the configured keys, in both forms, everywhere.
 */
@WebMvcTest(controllers = {ProjectController.class, CustomerController.class, PipelineStatusController.class,
        QuestionProfileController.class, ApiKeyController.class, KeyInfoController.class,
        StoredQuestionController.class, ProjectWordController.class})
@Import(AccessTestConfig.class)
class AccessMatrixTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    TestKeys testKeys;

    @MockitoBean
    ProjectService projects;
    @MockitoBean
    CustomerService customers;
    @MockitoBean
    PipelineStatusService pipeline;
    @MockitoBean
    QuestionProfileService questionProfiles;
    @MockitoBean
    ApiKeyService apiKeys;
    @MockitoBean
    StoredQuestionService storedQuestions;
    @MockitoBean
    ProjectWordService projectWords;

    private static final String PROJECT = "/api/v1/projects/" + MANUALS;
    private static final String CUSTOMER = "/api/v1/customers/" + ACME;

    @Test
    void projectResourcesFollowTheAccessTable() throws Exception {
        expect(HttpMethod.GET, PROJECT, row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.PUT, PROJECT, row(200, 200, 403, 200, 403, 404));
        expect(HttpMethod.DELETE, PROJECT, row(204, 204, 403, 403, 403, 404));
    }

    @Test
    void customersAreDisabledByThePlatformAndProjectsByACustomerKey() throws Exception {
        for (String action : new String[]{"/disable", "/enable"}) {
            expect(HttpMethod.POST, CUSTOMER + action, row(200, 403, 403, 403, 403, 403));
            expect(HttpMethod.POST, PROJECT + action, row(200, 200, 403, 403, 403, 404));
        }
        assertThat(mvc.perform(request(HttpMethod.POST, PROJECT + "/disable").header("X-API-Key", CUSTOMER_WRITE))
                .andReturn().getResponse().getStatus()).as("the body is optional").isEqualTo(200);
    }

    @Test
    void theHistoryOfACustomerNeedsACustomerKeyAndThatOfAllAPlatformKey() throws Exception {
        expect(HttpMethod.GET, CUSTOMER + "/events", row(200, 200, 200, 403, 403, 404));
        expect(HttpMethod.GET, "/api/v1/customers/events", row(200, 403, 403, 403, 403, 403));
    }

    @Test
    void aDisabledProjectIsReadableAndChangesAre409() throws Exception {
        testKeys.disabledProjects.add(MANUALS);
        try {
            assertThat(status(CUSTOMER_READ, HttpMethod.GET, PROJECT)).isEqualTo(200);
            for (String key : new String[]{PLATFORM_PLAIN, CUSTOMER_WRITE}) {
                assertThat(status(key, HttpMethod.PUT, PROJECT)).isEqualTo(409);
                assertThat(status(key, HttpMethod.PUT, PROJECT + "/words/peterbilt")).isEqualTo(409);
                assertThat(status(key, HttpMethod.POST, PROJECT + "/enable")).isEqualTo(200);
                assertThat(status(key, HttpMethod.DELETE, PROJECT)).isEqualTo(204);
            }
            assertThat(status(OTHER_CUSTOMER_WRITE, HttpMethod.PUT, PROJECT)).isEqualTo(404);
            assertThat(mvc.perform(request(HttpMethod.PUT, PROJECT).header("X-API-Key", CUSTOMER_WRITE)
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andReturn().getResponse().getContentAsString()).contains("Project " + MANUALS + " is disabled");
        } finally {
            testKeys.disabledProjects.clear();
        }
    }

    @Test
    void projectWordsAreReadWithAProjectAndWrittenWithAWriteKey() throws Exception {
        // Unlike deleting the project, removing one of its words is project WRITE, not a customer-key operation.
        expect(HttpMethod.GET, PROJECT + "/words", row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.PUT, PROJECT + "/words/peterbilt", row(200, 200, 403, 200, 403, 404));
        expect(HttpMethod.DELETE, PROJECT + "/words/peterbilt", row(204, 204, 403, 204, 403, 404));
        expect(HttpMethod.GET, "/api/v1/projects/" + DRAWINGS + "/words", row(200, 200, 200, 404, 404, 404),
                "a sibling project's words");
    }

    @Test
    void aSiblingProjectAndItsRunsAreNotFoundForAProjectKey() throws Exception {
        String sibling = "/api/v1/projects/" + DRAWINGS;
        expect(HttpMethod.GET, sibling, row(200, 200, 200, 404, 404, 404));
        expect(HttpMethod.GET, "/api/v1/pipeline/runs/" + DRAWINGS_RUN, row(200, 200, 200, 404, 404, 404));
    }

    @Test
    void childResourcesResolveToTheirProject() throws Exception {
        expect(HttpMethod.GET, "/api/v1/pipeline/runs/" + MANUALS_RUN, row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.GET, "/api/v1/pipeline/runs/" + FOREIGN_RUN, row(200, 404, 404, 404, 404, 200));
    }

    @Test
    void documentResourcesFollowTheirProject() throws Exception {
        String manuals = "/api/v1/documents/" + MANUALS_DOCUMENT;
        expect(HttpMethod.GET, manuals + "/questions", row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.GET, manuals + "/questions/summary", row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.GET, "/api/v1/documents/" + DRAWINGS_DOCUMENT + "/questions",
                row(200, 200, 200, 404, 404, 404), "a sibling project's document");
        expect(HttpMethod.GET, "/api/v1/documents/" + FOREIGN_DOCUMENT + "/questions/summary",
                row(200, 404, 404, 404, 404, 200));
        expect(HttpMethod.GET, PROJECT + "/questions/sample", row(200, 200, 200, 200, 200, 404));
    }

    @Test
    void customerResourcesAreReadableByTheCustomersProjectKeys() throws Exception {
        expect(HttpMethod.GET, CUSTOMER, row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.GET, "/api/v1/customers/" + OTHER, row(200, 404, 404, 404, 404, 200));
    }

    @Test
    void platformEndpointsRefuseEveryStoredKey() throws Exception {
        expect(HttpMethod.DELETE, CUSTOMER, row(204, 403, 403, 403, 403, 403));
        expect(HttpMethod.GET, "/api/v1/platform-keys", row(200, 403, 403, 403, 403, 403));
    }

    @Test
    void sharedResourcesAreReadableByEveryKey() throws Exception {
        expect(HttpMethod.GET, "/api/v1/question-profiles/" + BUILTIN_PROFILE, row(200, 200, 200, 200, 200, 200));
    }

    @Test
    void unscopedEndpointsCheckOnlyTheLevel() throws Exception {
        expect(HttpMethod.GET, "/api/v1/pipeline/summary", row(200, 200, 200, 200, 200, 200));
        expect(HttpMethod.GET, "/api/v1/whoami", row(200, 200, 200, 200, 200, 200));
    }

    @Test
    void keyAdministrationNeedsACustomerKeyOfThatCustomer() throws Exception {
        expect(HttpMethod.GET, CUSTOMER + "/api-keys", row(200, 200, 200, 403, 403, 404));
        expect(HttpMethod.GET, CUSTOMER + "/api-keys/" + ACME_API_KEY, row(200, 200, 200, 403, 403, 404));
        expect(HttpMethod.POST, CUSTOMER + "/api-keys/" + ACME_API_KEY + "/revoke", row(200, 200, 403, 403, 403, 404));
        expect(HttpMethod.GET, CUSTOMER + "/api-keys/" + OTHER_API_KEY, row(200, 404, 404, 404, 404, 200),
                "the key decides; the service then matches it to the path's customer");
    }

    @Test
    void theConfiguredKeyWorksInBothForms() throws Exception {
        assertThat(status(PLATFORM_HASHED, HttpMethod.GET, "/api/v1/platform-keys")).isEqualTo(200);
        assertThat(status(PLATFORM_HASHED, HttpMethod.DELETE, CUSTOMER)).isEqualTo(204);
    }

    @Test
    void anIdThatIsNotAUuidIsABadRequestBeforeAnyLookup() throws Exception {
        mvc.perform(request(HttpMethod.GET, "/api/v1/projects/not-a-uuid").header("X-API-Key", CUSTOMER_READ))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(400))
                .andExpect(r -> assertThat(r.getResponse().getContentType()).startsWith("application/problem+json"))
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("projectId must be a UUID"));
    }

    @Test
    void refusalsAreProblemDetailsThatSayOnlyWhatTheyMust() throws Exception {
        var notFound = mvc.perform(request(HttpMethod.GET, "/api/v1/projects/" + FOREIGN)
                .header("X-API-Key", CUSTOMER_WRITE)).andReturn().getResponse();
        assertThat(notFound.getStatus()).isEqualTo(404);
        assertThat(notFound.getContentAsString()).contains("Project " + FOREIGN + " not found")
                .doesNotContain(OTHER.toString());

        var forbidden = mvc.perform(request(HttpMethod.DELETE, PROJECT).header("X-API-Key", PROJECT_WRITE))
                .andReturn().getResponse();
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(forbidden.getContentAsString()).contains("needs a customer key");
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Expected statuses for: platform key, customer WRITE, customer READ, project WRITE (Manuals),
     * project READ (Manuals), other customer's WRITE key.
     */
    private static Map<String, Integer> row(int platform, int customerWrite, int customerRead, int projectWrite,
                                            int projectRead, int otherCustomer) {
        Map<String, Integer> row = new LinkedHashMap<>();
        row.put(PLATFORM_PLAIN, platform);
        row.put(CUSTOMER_WRITE, customerWrite);
        row.put(CUSTOMER_READ, customerRead);
        row.put(PROJECT_WRITE, projectWrite);
        row.put(PROJECT_READ, projectRead);
        row.put(OTHER_CUSTOMER_WRITE, otherCustomer);
        return row;
    }

    private void expect(HttpMethod method, String path, Map<String, Integer> expected) throws Exception {
        expect(method, path, expected, "");
    }

    /** Every key of the row is tried, and every mismatch reported, not only the first. */
    private void expect(HttpMethod method, String path, Map<String, Integer> expected, String note) throws Exception {
        SoftAssertions soft = new SoftAssertions();
        for (Map.Entry<String, Integer> e : expected.entrySet()) {
            soft.assertThat(status(e.getKey(), method, path))
                    .as("%s %s with the %s key %s", method, path, name(e.getKey()), note)
                    .isEqualTo(e.getValue());
        }
        soft.assertAll();
    }

    private int status(String key, HttpMethod method, String path) throws Exception {
        MockHttpServletRequestBuilder request = request(method, path).header("X-API-Key", key);
        if (method == HttpMethod.PUT || method == HttpMethod.POST) {
            request.contentType(MediaType.APPLICATION_JSON).content("{}");
        }
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private static String name(String key) {
        return switch (key) {
            case PLATFORM_PLAIN -> "platform";
            case PLATFORM_HASHED -> "platform (sha256)";
            default -> key.equals(CUSTOMER_WRITE) ? "customer WRITE"
                    : key.equals(CUSTOMER_READ) ? "customer READ"
                    : key.equals(PROJECT_WRITE) ? "project WRITE"
                    : key.equals(PROJECT_READ) ? "project READ"
                    : key.equals(OTHER_CUSTOMER_WRITE) ? "other customer's" : "unnamed";
        };
    }
}
