package net.peaxy.gata.intake.llm.failure;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository.Detail;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository.Summary;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The failure API's work: read-only, never changes a record. Errors are ResponseStatusException
 * like the rest of the ingestion API, rendered as problem details. Who may read what is decided
 * by the controller's {@code @Access}; a failure id is only found within the run in its path, so a
 * key for one run cannot read another run's failures by trying ids.
 */
@Service
public class LlmFailureService {

    /** Rows per page of a project's failures; pages beyond it use {@code before}. */
    static final int MAX_LIMIT = 500;

    /** A page of a project's failures, newest first. {@code next} is the {@code before} of the next page; null on the last. */
    public record Page(List<Summary> failures, @Nullable UUID next) {
    }

    private final LlmFailureRepository repository;
    private final ObjectStoreService store;

    public LlmFailureService(LlmFailureRepository repository, ObjectStoreService store) {
        this.repository = repository;
        this.store = store;
    }

    public List<Summary> forRun(UUID runId, @Nullable Step step, FailedCall.@Nullable Kind kind) {
        return repository.forRun(runId, step, kind);
    }

    public Page forProject(UUID projectId, @Nullable Step step, FailedCall.@Nullable Kind kind,
                           @Nullable String model, @Nullable UUID before, int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be 1 to " + MAX_LIMIT + ", not " + limit);
        }
        List<Summary> page = repository.forProject(projectId, step, kind, blankToNull(model), before, limit);
        return new Page(page, page.size() == limit ? page.getLast().id() : null);
    }

    public Detail detail(UUID runId, UUID failureId) {
        return repository.find(runId, failureId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "Model failure " + failureId + " not found in run " + runId));
    }

    /**
     * The request body as it was sent, ready to POST to an OpenAI-compatible /v1/chat/completions.
     *
     * @param model        sent in place of the recorded model; only the model changes, so prompt,
     *                     schema and sampling stay as they were and a comparison is fair
     * @param inlineImages put each recorded image back as a data URL; without it, images stay as
     *                     placeholders (useful to read a vision request without megabytes of base64)
     */
    public ObjectNode request(UUID runId, UUID failureId, @Nullable String model, boolean inlineImages) {
        Detail detail = detail(runId, failureId);
        // A copy: the record itself is never changed.
        ObjectNode body = (ObjectNode) detail.request().deepCopy();
        if (model != null && !model.isBlank()) {
            body.put("model", model.strip());
        }
        if (inlineImages && !detail.images().isEmpty()) {
            replaceStrings(body, dataUrls(detail.images()));
        }
        return body;
    }

    /** placeholder -> data URL, reading each image from the object store. */
    private Map<String, String> dataUrls(JsonNode images) {
        Map<String, String> urls = new HashMap<>();
        for (Map.Entry<String, JsonNode> image : images.properties()) {
            JsonNode key = image.getValue().get("key");
            if (key == null || !key.isString()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Image " + image.getKey() + " was recorded without the object key it was read from");
            }
            String mimeType = image.getValue().path("mimeType").asString("application/octet-stream");
            urls.put(image.getKey(), "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(read(key.asString())));
        }
        return urls;
    }

    private byte[] read(String key) {
        try (InputStream in = store.open(key)) {
            return in.readAllBytes();
        } catch (ObjectNotFoundException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Image " + key + " is no longer in the object store; the request can only be read with inlineImages=false");
        } catch (IOException e) {
            throw new UncheckedIOException("Reading image " + key, e);
        }
    }

    /**
     * Replaces every string value that is a key of {@code replacements}, at any depth. Placeholders
     * sit in {@code messages[].content[].image_url.url}, but walking the whole body keeps this
     * correct for any message shape a step sends.
     */
    static void replaceStrings(JsonNode node, Map<String, String> replacements) {
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> property : List.copyOf(object.properties())) {
                JsonNode value = property.getValue();
                String replacement = value.isString() ? replacements.get(value.asString()) : null;
                if (replacement != null) {
                    object.put(property.getKey(), replacement);
                } else {
                    replaceStrings(value, replacements);
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                replaceStrings(array.get(i), replacements);
            }
        }
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
