package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.search.Corpus;
import net.peaxy.gata.intake.search.EvaluationService;
import net.peaxy.gata.intake.search.SearchController;
import net.peaxy.gata.intake.search.SearchException;
import net.peaxy.gata.intake.search.SearchService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** How {@code corpus} reaches the search, and that naming a baseline opens no project the key cannot read. */
@WebMvcTest(controllers = SearchController.class)
@Import(AccessTestConfig.class)
class SearchCorpusAccessTest {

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
    void theCorpusIsPassedOnAndAbsentIsNull() throws Exception {
        assertThat(search(PROJECT_READ, MANUALS, ",\"corpus\":\"SIMPLE\"").getStatus()).isEqualTo(200);
        verify(search).search(any(), eq(Corpus.SIMPLE));

        assertThat(search(PROJECT_READ, MANUALS, "").getStatus()).isEqualTo(200);
        verify(search).search(any(), isNull());
    }

    @Test
    void aBaselineOfAForeignOrSiblingProjectIsNotFound() throws Exception {
        assertThat(search(CUSTOMER_READ, FOREIGN, ",\"corpus\":\"SIMPLE\"").getStatus()).isEqualTo(404);
        assertThat(search(PROJECT_READ, DRAWINGS, ",\"corpus\":\"STRUCTURE\"").getStatus()).isEqualTo(404);
        verify(search, never()).search(any(), any());
    }

    @Test
    void anUnknownCorpusIsABadRequestAndAnUnbuiltOneAConflict() throws Exception {
        assertThat(search(PROJECT_READ, MANUALS, ",\"corpus\":\"RAW\"").getStatus()).isEqualTo(400);

        when(search.search(any(), eq(Corpus.SIMPLE))).thenThrow(new SearchException.NotBuilt(MANUALS, BaselineLevel.SIMPLE));
        MockHttpServletResponse unbuilt = search(PROJECT_READ, MANUALS, ",\"corpus\":\"SIMPLE\"");
        assertThat(unbuilt.getStatus()).isEqualTo(409);
        assertThat(unbuilt.getContentAsString()).contains("/baseline?levels=SIMPLE");
    }

    private MockHttpServletResponse search(String key, UUID project, String more) throws Exception {
        return mvc.perform(post("/api/v1/search").header("X-API-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"torque\",\"projectIds\":[\"" + project + "\"]" + more + "}"))
                .andReturn().getResponse();
    }
}
