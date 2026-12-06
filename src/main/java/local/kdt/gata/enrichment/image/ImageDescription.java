package local.kdt.gata.enrichment.image;

import local.kdt.gata.llm.JsonSchema;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * What the vision model says about one image. This is the JSON shape the model must return.
 *
 * <p>The fields are kept apart, rather than packed into one paragraph, because each has its own use:
 * {@code decorative} lets step 50 skip images that carry no information, {@code kind} lets
 * retrieval filter by image type, {@code visibleText} goes to full-text search, where part numbers
 * and codes match exactly, and {@code labels} answers questions like "which component is labeled C".
 *
 * @param kind        closest category
 * @param decorative  true for logos, icons, separators, and blank images
 * @param title       short label, at most about 12 words
 * @param description a few sentences on what the image shows and what it is for
 * @param visibleText legible text, labels, numbers, and units in reading order; empty if none
 * @param labels      callouts with what they point to, for example "C: power connector"
 */
public record ImageDescription(ImageKind kind, boolean decorative, String title, String description,
                               String visibleText, List<String> labels) {

    /**
     * Tidies what the model returned. The schema guarantees the fields exist, but a model can still
     * send blank strings or blank list entries, and nothing downstream should have to check for that.
     */
    public ImageDescription {
        kind = kind == null ? ImageKind.OTHER : kind;
        title = title == null ? "" : title.strip();
        description = description == null ? "" : description.strip();
        visibleText = visibleText == null ? "" : visibleText.strip();
        labels = labels == null ? List.of()
                : labels.stream().filter(l -> l != null && !l.isBlank()).map(String::strip).toList();
    }

    /**
     * The JSON schema sent as {@code response_format}. Strict mode needs every property listed in
     * {@code required} and {@code additionalProperties: false}; optional content is expressed as an
     * empty string or an empty list rather than a missing field.
     */
    static final JsonSchema SCHEMA = new JsonSchema("image_description", Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("kind", "decorative", "title", "description", "visibleText", "labels"),
            "properties", Map.of(
                    "kind", Map.of("type", "string",
                            "enum", Arrays.stream(ImageKind.values()).map(Enum::name).toList()),
                    "decorative", Map.of("type", "boolean"),
                    "title", Map.of("type", "string"),
                    "description", Map.of("type", "string"),
                    "visibleText", Map.of("type", "string"),
                    "labels", Map.of("type", "array", "items", Map.of("type", "string")))));
}