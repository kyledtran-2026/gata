package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.chunking.SpacingDecisionController;
import net.peaxy.gata.intake.chunking.SpacingDecisionService;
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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The rows of {@code SpacingDecisionController} in claude/key-management-plan.md, with every kind of
 * key. The service is a mock, so a 2xx means the request reached the handler, a 403 is a READ key on
 * a WRITE operation and a 404 came from the access check.
 */
@WebMvcTest(controllers = SpacingDecisionController.class)
@Import(AccessTestConfig.class)
class SpacingDecisionAccessTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    SpacingDecisionService decisions;

    private static final String BODY = "{\"clause\": \"u nd erbody pa rts\", \"reading\": \"underbody parts\"}";

    @Test
    void readingTheDecisionsNeedsReadOnTheProject() throws Exception {
        for (String path : new String[]{"/spacing-decisions", "/spacing-decisions/word-candidates"}) {
            expect(HttpMethod.GET, "/api/v1/projects/" + MANUALS + path, row(200, 200, 200, 200, 200, 404));
            expect(HttpMethod.GET, "/api/v1/projects/" + DRAWINGS + path, row(200, 200, 200, 404, 404, 404));
            expect(HttpMethod.GET, "/api/v1/projects/" + FOREIGN + path, row(200, 404, 404, 404, 404, 200));
        }
    }

    @Test
    void decidingReviewingAndDeletingNeedWrite() throws Exception {
        String project = "/api/v1/projects/" + MANUALS;
        expect(HttpMethod.POST, project + "/spaced-clauses/decide", row(200, 200, 403, 200, 403, 404));
        expect(HttpMethod.PUT, project + "/spacing-decisions", row(200, 200, 403, 200, 403, 404));
        expect(HttpMethod.DELETE, project + "/spacing-decisions/" + UUID.randomUUID(), row(204, 204, 403, 204, 403, 404));
        expect(HttpMethod.POST, "/api/v1/projects/" + FOREIGN + "/spaced-clauses/decide", row(200, 404, 404, 404, 404, 200));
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
            int status = mvc.perform(request(method, path).header("X-API-Key", e.getKey())
                            .contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andReturn().getResponse().getStatus();
            soft.assertThat(status).as("%s %s with %s", method, path, e.getKey()).isEqualTo(e.getValue());
        }
        soft.assertAll();
    }
}
