package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.intake.catalog.CatalogDocuments.LookupValue;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static net.peaxy.gata.intake.catalog.CatalogTestEnums.FINISH;
import static net.peaxy.gata.intake.catalog.CatalogTestEnums.PAINT_COLOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The controller on its own (standalone MockMvc): shape, caching and 404. Who may call it is
 * {@code AccessRegistryTest}'s and the access tests' concern.
 */
class EnumCatalogControllerTest {

    private final AtomicInteger renders = new AtomicInteger();

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new EnumCatalogController(new CatalogDocuments(() -> {
        renders.incrementAndGet();
        return CatalogDocuments.render(EnumCatalog.of(List.of(PAINT_COLOR, FINISH)), "1.2.3-test",
                Map.of("doctypes", List.of(new LookupValue("pdf", "PDF document"))), JsonMapper.builder().build());
    }))).build();

    @Test
    void servesEveryEnumAndTheLookups() throws Exception {
        mvc.perform(get("/api/v1/enums"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=3600, private"))
                .andExpect(header().exists("ETag"))
                .andExpect(jsonPath("$.build").value("1.2.3-test"))
                .andExpect(jsonPath("$.enums[0].name").value("finish"))
                .andExpect(jsonPath("$.enums[0].values[1].code").value("gloss"))
                .andExpect(jsonPath("$.enums[0].values[1].attributes.sheen").value(90))
                .andExpect(jsonPath("$.enums[1].name").value("paintColor"))
                .andExpect(jsonPath("$.enums[1].columns[0]").value("paint.color"))
                .andExpect(jsonPath("$.enums[1].values[0].label").value("Red"))
                .andExpect(jsonPath("$.enums[1].values[0].order").value(1))
                // Empty attributes are left out.
                .andExpect(jsonPath("$.enums[1].values[0].attributes").doesNotExist())
                .andExpect(jsonPath("$.lookups.doctypes[0].code").value("pdf"));
    }

    @Test
    void servesOneEnumByName() throws Exception {
        mvc.perform(get("/api/v1/enums/paintColor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("paintColor"))
                .andExpect(jsonPath("$.values.length()").value(3));
    }

    @Test
    void anUnknownNameIs404() throws Exception {
        mvc.perform(get("/api/v1/enums/nope")).andExpect(status().isNotFound());
    }

    @Test
    void theCurrentEtagGets304AndTheDocumentsAreMadeOnce() throws Exception {
        MvcResult first = mvc.perform(get("/api/v1/enums")).andExpect(status().isOk()).andReturn();
        String etag = first.getResponse().getHeader("ETag");

        mvc.perform(get("/api/v1/enums").header("If-None-Match", etag))
                .andExpect(status().isNotModified());
        mvc.perform(get("/api/v1/enums").header("If-None-Match", "\"0000000000000000\""))
                .andExpect(status().isOk());
        String oneTag = mvc.perform(get("/api/v1/enums/finish")).andReturn().getResponse().getHeader("ETag");
        assertThat(oneTag).isNotEqualTo(etag);
        assertThat(renders).hasValue(1);
    }
}
