package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.ingestion.settings.DocumentParseOptionsController;
import net.peaxy.gata.intake.ingestion.settings.DocumentParseOptionsService;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The rows of {@code DocumentParseOptionsController} in claude/key-management-plan.md, with every
 * kind of key, as {@link AccessMatrixTest} checks the other shapes. The service is a mock, so a 2xx
 * means the request reached the handler.
 */
@WebMvcTest(controllers = DocumentParseOptionsController.class)
@Import(AccessTestConfig.class)
class DocumentParseOptionsAccessTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    DocumentParseOptionsService service;

    @Test
    void aDocumentsParseOptionsFollowItsProject() throws Exception {
        String manuals = "/api/v1/documents/" + MANUALS_DOCUMENT + "/parse-options";
        expect(HttpMethod.GET, manuals, row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.PUT, manuals, row(200, 200, 403, 200, 403, 404));
        expect(HttpMethod.DELETE, manuals, row(204, 204, 403, 204, 403, 404));
    }

    @Test
    void anotherProjectsDocumentIsNotFound() throws Exception {
        expect(HttpMethod.GET, "/api/v1/documents/" + DRAWINGS_DOCUMENT + "/parse-options",
                row(200, 200, 200, 404, 404, 404));
        expect(HttpMethod.PUT, "/api/v1/documents/" + FOREIGN_DOCUMENT + "/parse-options",
                row(200, 404, 404, 404, 404, 200));
    }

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
        SoftAssertions soft = new SoftAssertions();
        for (Map.Entry<String, Integer> e : expected.entrySet()) {
            MockHttpServletRequestBuilder request = request(method, path).header("X-API-Key", e.getKey());
            if (method == HttpMethod.PUT) {
                request.contentType(MediaType.APPLICATION_JSON).content("{\"ocrMode\":\"OCR\"}");
            }
            soft.assertThat(mvc.perform(request).andReturn().getResponse().getStatus())
                    .as("%s %s", method, path)
                    .isEqualTo(e.getValue());
        }
        soft.assertAll();
    }
}
