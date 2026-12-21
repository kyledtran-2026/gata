package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.chunking.SpacedClauseController;
import net.peaxy.gata.intake.chunking.SpacedClauseRepository;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeEach;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The rows of {@code SpacedClauseController} in claude/key-management-plan.md, with every kind of
 * key. The repository is a mock that knows every run and project, so a 200 means the request
 * reached the handler and a 404 came from the access check.
 */
@WebMvcTest(controllers = SpacedClauseController.class)
@Import(AccessTestConfig.class)
class SpacedClauseAccessTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    SpacedClauseRepository repository;

    @BeforeEach
    void everythingExists() {
        given(repository.runExists(any())).willReturn(true);
        given(repository.projectActive(any())).willReturn(true);
    }

    @Test
    void aRunsClausesFollowItsProject() throws Exception {
        expect("/api/v1/runs/" + MANUALS_RUN + "/spaced-clauses", row(200, 200, 200, 200, 200, 404));
        expect("/api/v1/runs/" + DRAWINGS_RUN + "/spaced-clauses", row(200, 200, 200, 404, 404, 404));
        expect("/api/v1/runs/" + FOREIGN_RUN + "/spaced-clauses", row(200, 404, 404, 404, 404, 200));
    }

    @Test
    void aProjectsClausesAndFragmentsNeedTheProject() throws Exception {
        for (String path : new String[]{"/spaced-clauses", "/spaced-fragments"}) {
            expect("/api/v1/projects/" + MANUALS + path, row(200, 200, 200, 200, 200, 404));
            expect("/api/v1/projects/" + DRAWINGS + path, row(200, 200, 200, 404, 404, 404));
            expect("/api/v1/projects/" + FOREIGN + path, row(200, 404, 404, 404, 404, 200));
        }
    }

    @Test
    void anUnknownOutcomeIsABadRequest() throws Exception {
        int status = mvc.perform(request(HttpMethod.GET, "/api/v1/runs/" + MANUALS_RUN + "/spaced-clauses?outcome=maybe")
                .header("X-API-Key", PLATFORM_PLAIN)).andReturn().getResponse().getStatus();
        SoftAssertions soft = new SoftAssertions();
        soft.assertThat(status).isEqualTo(400);
        soft.assertAll();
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
            soft.assertThat(status).as("GET %s with %s", path, e.getKey()).isEqualTo(e.getValue());
        }
        soft.assertAll();
    }
}
