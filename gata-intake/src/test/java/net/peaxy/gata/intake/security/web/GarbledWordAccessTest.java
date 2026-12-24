package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.chunking.GarbledWordRepository;
import net.peaxy.gata.intake.chunking.GarbledWordController;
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

/** The rows of {@code GarbledWordController} in claude/key-management-plan.md, with every kind of key. */
@WebMvcTest(controllers = GarbledWordController.class)
@Import(AccessTestConfig.class)
class GarbledWordAccessTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    GarbledWordRepository repository;

    @BeforeEach
    void everythingExists() {
        given(repository.runExists(any())).willReturn(true);
        given(repository.projectActive(any())).willReturn(true);
    }

    @Test
    void aRunsReportFollowsItsProject() throws Exception {
        expect("/api/v1/runs/" + MANUALS_RUN + "/garbled", row(200, 200, 200, 200, 200, 404));
        expect("/api/v1/runs/" + DRAWINGS_RUN + "/garbled", row(200, 200, 200, 404, 404, 404));
        expect("/api/v1/runs/" + FOREIGN_RUN + "/garbled", row(200, 404, 404, 404, 404, 200));
    }

    @Test
    void aProjectsDocumentsNeedTheProject() throws Exception {
        expect("/api/v1/projects/" + MANUALS + "/garbled-documents", row(200, 200, 200, 200, 200, 404));
        expect("/api/v1/projects/" + DRAWINGS + "/garbled-documents", row(200, 200, 200, 404, 404, 404));
        expect("/api/v1/projects/" + FOREIGN + "/garbled-documents", row(200, 404, 404, 404, 404, 200));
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
