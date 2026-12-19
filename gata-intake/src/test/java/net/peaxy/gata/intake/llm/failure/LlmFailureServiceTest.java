package net.peaxy.gata.intake.llm.failure;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository.Detail;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository.Summary;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LlmFailureServiceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID RUN = UUID.randomUUID();
    private static final UUID FAILURE = UUID.randomUUID();
    private static final String PLACEHOLDER = "gata-image:sha256:abc123";

    private LlmFailureRepository repository;
    private ObjectStoreService store;
    private LlmFailureService service;

    @BeforeEach
    void setUp() {
        repository = mock(LlmFailureRepository.class);
        store = mock(ObjectStoreService.class);
        service = new LlmFailureService(repository, store);
    }

    private static Summary summary(UUID id) {
        return new Summary(id, RUN, Step.DESCRIBE_IMAGES, ItemRef.Type.IMAGE, "element:7", "element 7, page 3", null, 7, 2, 1,
                FailedCall.Kind.TRUNCATED, "cut off", "gemma4-12b", "v1", 1200, Instant.now());
    }

    /** A vision request as stored: the image is a placeholder, listed in images with its key. */
    private Detail visionFailure(String imagesJson) {
        JsonNode request = JSON.readTree("""
                {"model":"gemma4-12b","temperature":0.4,"max_tokens":4096,"seed":42,
                 "messages":[{"role":"system","content":"Describe."},
                             {"role":"user","content":[{"type":"image_url","image_url":{"url":"%s"}},
                                                       {"type":"text","text":"What is shown?"}]}]}
                """.formatted(PLACEHOLDER));
        Detail detail = new Detail(summary(FAILURE), "http://model:8000/v1", request, JSON.readTree(imagesJson), null);
        when(repository.find(RUN, FAILURE)).thenReturn(Optional.of(detail));
        return detail;
    }

    @Test
    void aFailureOfAnotherRunIsNotFound() {
        when(repository.find(any(), any())).thenReturn(Optional.empty());

        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.detail(RUN, FAILURE));

        assertEquals(HttpStatus.NOT_FOUND, e.getStatusCode());
    }

    @Test
    void theModelOverrideChangesOnlyTheModel() {
        Detail detail = visionFailure("{}");

        ObjectNode body = service.request(RUN, FAILURE, "qwen3-vl-8b", false);

        assertEquals("qwen3-vl-8b", body.get("model").asString());
        body.put("model", "gemma4-12b");
        assertEquals(detail.request(), body, "everything else is as sent");
    }

    @Test
    void imagesArePutBackAndTheRecordIsNotChanged() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 9, 9};
        Detail detail = visionFailure("""
                {"%s":{"key":"c/p/r1/images/fig7.png","mimeType":"image/png","bytes":6}}""".formatted(PLACEHOLDER));
        when(store.open(eq("c/p/r1/images/fig7.png"))).thenReturn(new ByteArrayInputStream(png));

        ObjectNode body = service.request(RUN, FAILURE, null, true);

        String url = body.get("messages").get(1).get("content").get(0).get("image_url").get("url").asString();
        assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(png), url);
        assertTrue(detail.request().toString().contains(PLACEHOLDER), "the stored request keeps its placeholder");
    }

    @Test
    void anImageNoLongerStoredIsAConflict() {
        visionFailure("""
                {"%s":{"key":"gone.png","mimeType":"image/png","bytes":6}}""".formatted(PLACEHOLDER));
        when(store.open("gone.png")).thenThrow(new ObjectNotFoundException("gone.png"));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.request(RUN, FAILURE, null, true));

        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        // Without the images the request can still be read.
        assertEquals(PLACEHOLDER, service.request(RUN, FAILURE, null, false)
                .get("messages").get(1).get("content").get(0).get("image_url").get("url").asString());
    }

    @Test
    void anImageRecordedWithoutItsKeyIsAConflict() {
        visionFailure("""
                {"%s":{"key":null,"mimeType":"image/png","bytes":6}}""".formatted(PLACEHOLDER));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.request(RUN, FAILURE, null, true));

        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
    }

    @Test
    void projectPagesEndWhenShorterThanTheLimit() {
        UUID project = UUID.randomUUID();
        Summary a = summary(UUID.randomUUID());
        Summary b = summary(UUID.randomUUID());
        when(repository.forProject(project, null, null, null, null, 2)).thenReturn(List.of(a, b));
        when(repository.forProject(project, null, null, null, b.id(), 2)).thenReturn(List.of());

        assertEquals(b.id(), service.forProject(project, null, null, " ", null, 2).next());
        assertNull(service.forProject(project, null, null, null, b.id(), 2).next());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.forProject(project, null, null, null, null, 0)).getStatusCode());
    }
}
