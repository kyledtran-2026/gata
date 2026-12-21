package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.extraction.textlayer.TextLayerCheckController;
import net.peaxy.gata.intake.extraction.textlayer.TextLayerCheckService;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.Map;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** The row of {@code TextLayerCheckController} in claude/key-management-plan.md, with every kind of key. */
@WebMvcTest(controllers = TextLayerCheckController.class)
@Import(AccessTestConfig.class)
class TextLayerCheckAccessTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    TextLayerCheckService service;

    @Test
    void theCheckFollowsTheDocumentsProject() throws Exception {
        expect("/api/v1/documents/" + MANUALS_DOCUMENT + "/text-layer-check", row(200, 200, 200, 200, 200, 404));
        expect("/api/v1/documents/" + DRAWINGS_DOCUMENT + "/text-layer-check", row(200, 200, 200, 404, 404, 404));
        expect("/api/v1/documents/" + FOREIGN_DOCUMENT + "/text-layer-check", row(200, 404, 404, 404, 404, 200));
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

    private void expect(String path, Map<String, Integer> expected) throws Exception {
        SoftAssertions soft = new SoftAssertions();
        for (Map.Entry<String, Integer> e : expected.entrySet()) {
            int status = mvc.perform(request(HttpMethod.GET, path).header("X-API-Key", e.getKey()))
                    .andReturn().getResponse().getStatus();
            soft.assertThat(status).as("GET %s", path).isEqualTo(e.getValue());
        }
        soft.assertAll();
    }
}
