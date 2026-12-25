package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.ingestion.settings.DocumentSubjectController;
import net.peaxy.gata.intake.ingestion.settings.DocumentSubjectService;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.Map;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The rows of {@code DocumentSubjectController} in claude/key-management-plan.md with every kind of
 * key. The service is a mock, so a 2xx means the request reached the handler.
 */
@WebMvcTest(controllers = DocumentSubjectController.class)
@Import(AccessTestConfig.class)
class DocumentSubjectAccessTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    DocumentSubjectService service;

    @Test
    void aDocumentsSubjectFollowsItsProject() throws Exception {
        String manuals = "/api/v1/documents/" + MANUALS_DOCUMENT + "/subject";
        expect(HttpMethod.GET, manuals, row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.PUT, manuals, row(200, 200, 403, 200, 403, 404));
        expect(HttpMethod.DELETE, manuals, row(204, 204, 403, 204, 403, 404));
        verify(service, atLeastOnce()).set(MANUALS_DOCUMENT, "Peterbilt Model 520");
    }

    @Test
    void anotherProjectsDocumentIsNotFound() throws Exception {
        expect(HttpMethod.GET, "/api/v1/documents/" + DRAWINGS_DOCUMENT + "/subject", row(200, 200, 200, 404, 404, 404));
        expect(HttpMethod.PUT, "/api/v1/documents/" + FOREIGN_DOCUMENT + "/subject", row(200, 404, 404, 404, 404, 200));
    }

    private MockHttpServletResponse call(String key, HttpMethod method, String path) throws Exception {
        return mvc.perform(request(method, path).header("X-API-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\": \"Peterbilt Model 520\"}")).andReturn().getResponse();
    }

    /** Platform, customer WRITE, customer READ, project WRITE (Manuals), project READ (Manuals), other customer's key. */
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
        SoftAssertions soft = new SoftAssertions();
        for (Map.Entry<String, Integer> e : expected.entrySet()) {
            soft.assertThat(call(e.getKey(), method, path).getStatus()).as("%s %s with %s", method, path, e.getKey())
                    .isEqualTo(e.getValue());
        }
        soft.assertAll();
    }
}
