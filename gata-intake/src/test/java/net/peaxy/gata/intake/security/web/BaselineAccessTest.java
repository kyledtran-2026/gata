package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.baseline.BaselineBuildService;
import net.peaxy.gata.intake.baseline.BaselineController;
import net.peaxy.gata.intake.baseline.BaselineException;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The rows of {@code BaselineController} in claude/key-management-plan.md with every kind of key, and
 * how {@code levels} and the refusals travel. The service is a mock, so a 2xx means the request
 * reached the handler.
 */
@WebMvcTest(controllers = BaselineController.class)
@Import(AccessTestConfig.class)
class BaselineAccessTest {

    private static final String BASELINE = "/api/v1/projects/" + MANUALS + "/baseline";

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    BaselineBuildService baselines;

    @Test
    void readingNeedsReadAndBuildingAndDeletingNeedWrite() throws Exception {
        expect(HttpMethod.GET, BASELINE, row(200, 200, 200, 200, 200, 404));
        expect(HttpMethod.POST, BASELINE, row(202, 202, 403, 202, 403, 404));
        expect(HttpMethod.DELETE, BASELINE, row(204, 204, 403, 204, 403, 404));
        expect(HttpMethod.GET, "/api/v1/projects/" + DRAWINGS + "/baseline", row(200, 200, 200, 404, 404, 404));
        expect(HttpMethod.POST, "/api/v1/projects/" + FOREIGN + "/baseline", row(202, 404, 404, 404, 404, 202));
    }

    @Test
    void levelsAreACommaSeparatedListAndNullWhenLeftOut() throws Exception {
        call(PLATFORM_PLAIN, HttpMethod.POST, BASELINE + "?levels=SIMPLE,STRUCTURE");
        verify(baselines).start(MANUALS, Set.of(BaselineLevel.SIMPLE, BaselineLevel.STRUCTURE));

        call(PLATFORM_PLAIN, HttpMethod.DELETE, BASELINE);
        verify(baselines).delete(MANUALS, null);

        assertThat(call(PLATFORM_PLAIN, HttpMethod.POST, BASELINE + "?levels=ENRICHED").getStatus()).isEqualTo(400);
    }

    @Test
    void refusalsAreProblemDetails() throws Exception {
        when(baselines.start(any(), any())).thenThrow(new BaselineException.Busy(MANUALS));

        MockHttpServletResponse busy = call(PLATFORM_PLAIN, HttpMethod.POST, BASELINE);
        assertThat(busy.getStatus()).isEqualTo(409);
        assertThat(busy.getContentType()).startsWith("application/problem+json");
        assertThat(busy.getContentAsString()).contains("being built");
    }

    private MockHttpServletResponse call(String key, HttpMethod method, String path) throws Exception {
        return mvc.perform(request(method, path).header("X-API-Key", key)).andReturn().getResponse();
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
