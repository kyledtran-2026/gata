package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.intake.llm.JsonSchema;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * What the vision model says about one image. This is the JSON shape the model must return.
 *
 * <p>The fields are kept apart, rather than packed into one paragraph, because each has its own use:
 * {@code decorative} lets step 500 skip images that carry no information, {@code kind} lets
 * retrieval filter by image type and step 320 find tables MinerU read as images, {@code visibleText}
 * goes to full-text search, where part numbers and codes match exactly, and {@code labels} answers
 * questions like "which component is labeled C".
 *
 * <p><b>Field order.</b> The model generates the fields in {@link #FIELD_ORDER}: it writes what it
 * sees (title, description, text, callouts) first and only then chooses {@code kind} and
 * {@code decorative}, so the category is decided from its own reading of the whole image rather
 * than guessed from a first glance. That is what tells a drawing with a legend from a table: by the
 * time the model chooses the kind, it has already described the drawing. The record components
 * keep their own order; Jackson reads the answer by name.
 *
 * <p><b>Limits.</b> Every string has a maxLength and the list a maxItems. llama.cpp and vLLM turn
 * the schema into a grammar, so the limits hold while the model generates: a model caught in a
 * repetition loop (Gemma 4 does this under constrained decoding) ends the field at its limit
 * instead of writing until max-tokens. Each limit stays below 2000, the largest repetition count
 * llama.cpp's grammar accepts. The worst case of all fields together is about 7,000 characters.
 * All-caps names and part numbers take one token per two or three characters, so that is up to
 * about 3,500 tokens, within gata.enrichment.image.max-tokens (6,144).
 *
 * @param kind        closest category
 * @param decorative  true for logos, icons, separators, and blank images
 * @param title       short label, at most about 12 words
 * @param description a few sentences on what the image shows and what it is for
 * @param visibleText legible text, labels, numbers, and units in reading order; empty if none
 * @param labels      callouts (a letter or number on the image) with what they point to, for
 *                    example "C: power connector"; names printed in boxes belong in visibleText
 */
public record ImageDescription(ImageKind kind, boolean decorative, String title, String description,
                               String visibleText, List<String> labels) {

    static final int MAX_TITLE = 100;
    static final int MAX_DESCRIPTION = 1200;
    static final int MAX_VISIBLE_TEXT = 1500;
    static final int MAX_LABELS = 40;
    static final int MAX_LABEL = 100;

    /** The order the model generates the fields in: what it sees first, the category last. */
    static final List<String> FIELD_ORDER = List.of("title", "description", "visibleText", "labels", "kind", "decorative");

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
     * empty string or an empty list rather than a missing field. {@code properties} is ordered
     * ({@link JsonSchema#ordered}) because its order is the generation order; inside one property
     * the order does not matter.
     */
    static final JsonSchema SCHEMA = new JsonSchema("image_description", JsonSchema.ordered(
            "type", "object",
            "additionalProperties", false,
            "required", FIELD_ORDER,
            "properties", JsonSchema.ordered(
                    "title", Map.of("type", "string", "maxLength", MAX_TITLE),
                    "description", Map.of("type", "string", "maxLength", MAX_DESCRIPTION),
                    "visibleText", Map.of("type", "string", "maxLength", MAX_VISIBLE_TEXT),
                    "labels", Map.of("type", "array", "maxItems", MAX_LABELS,
                            "items", Map.of("type", "string", "maxLength", MAX_LABEL)),
                    "kind", Map.of("type", "string",
                            "enum", Arrays.stream(ImageKind.values()).map(Enum::name).toList()),
                    "decorative", Map.of("type", "boolean"))));
}
