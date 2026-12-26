package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.search.EvaluationService;
import net.peaxy.gata.intake.search.EvaluationSet;
import net.peaxy.gata.intake.search.SearchController;
import net.peaxy.gata.intake.search.SearchService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Search and evaluate name their projects in the body, so the path check cannot see them: every
 * project id is checked before anything is searched. One foreign or sibling project in the list
 * refuses the whole request, and the search service is never called.
 */
@WebMvcTest(controllers = SearchController.class)
@Import(AccessTestConfig.class)
class SearchBodyAccessTest {

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;
    @MockitoBean
    SearchService search;
    @MockitoBean
    EvaluationService evaluation;

    @Test
    void oneForeignProjectRefusesTheWholeSearch() throws Exception {
        assertThat(search(CUSTOMER_READ, MANUALS, FOREIGN)).isEqualTo(404);
        assertThat(search(PROJECT_READ, MANUALS, DRAWINGS)).as("a sibling project").isEqualTo(404);
        verify(search, never()).query(any(), any(), any(), any(), any(), any(), any(), any());
        verify(search, never()).search(any());
    }

    @Test
    void projectsWithinReachAreSearched() throws Exception {
        assertThat(search(CUSTOMER_READ, MANUALS, DRAWINGS)).isEqualTo(200);
        assertThat(search(PROJECT_READ, MANUALS)).isEqualTo(200);
        assertThat(search(PLATFORM_PLAIN, MANUALS, FOREIGN)).isEqualTo(200);
    }

    @Test
    void aNullProjectIdIsABadRequestAndAnEmptyListIsLeftToTheSearchsOwnCheck() throws Exception {
        int nullEntry = mvc.perform(post("/api/v1/search").header("X-API-Key", CUSTOMER_READ)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"torque\",\"projectIds\":[\"" + MANUALS + "\",null]}"))
                .andReturn().getResponse().getStatus();
        assertThat(nullEntry).isEqualTo(400);

        search(CUSTOMER_READ);
        verify(search).query(eq("torque"), eq(List.of()), any(), any(), any(), any(), any(), any());
    }

    @Test
    void anEvaluationSetWithAForeignProjectIsRefusedBeforeItRuns() throws Exception {
        when(evaluation.parse(anyString())).thenReturn(set(MANUALS, FOREIGN));
        assertThat(evaluate(CUSTOMER_READ)).isEqualTo(404);
        verify(evaluation, never()).evaluate(any());

        when(evaluation.parse(anyString())).thenReturn(set(MANUALS, DRAWINGS));
        assertThat(evaluate(CUSTOMER_READ)).isEqualTo(200);
        verify(evaluation).evaluate(any());
    }

    private int search(String key, UUID... projects) throws Exception {
        String ids = List.of(projects).stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(","));
        return mvc.perform(post("/api/v1/search").header("X-API-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"torque\",\"projectIds\":[" + ids + "]}"))
                .andReturn().getResponse().getStatus();
    }

    private int evaluate(String key) throws Exception {
        return mvc.perform(post("/api/v1/search/evaluate").header("X-API-Key", key)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("questions: []"))
                .andReturn().getResponse().getStatus();
    }

    private static EvaluationSet set(UUID... projects) {
        return new EvaluationSet(List.of(projects), null, null, null, null, null);
    }
}
