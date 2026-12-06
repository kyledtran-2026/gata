package local.kdt.gata.enrichment.image;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.jspecify.annotations.Nullable;

/**
 * Result of {@link ImageDescriber#describe}. Sealed so callers handle both cases with an exhaustive
 * switch: a skipped image still gets a row in step 50 (marked as skipped), it just has no description.
 *
 * <p>Model failures are not an outcome; they are thrown as {@code LlmException}, so the pipeline's
 * retry handling decides what happens, the same as for every other model call.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "outcome")
@JsonSubTypes({
        @JsonSubTypes.Type(value = ImageOutcome.Described.class, name = "described"),
        @JsonSubTypes.Type(value = ImageOutcome.Skipped.class, name = "skipped")})
public sealed interface ImageOutcome {

    /** Null when the image format's header could not be read. */
    @Nullable ImageSize size();

    /**
     * @param model      vision model that wrote the description, stored so a model change can be detected
     * @param durationMs time spent in the model call
     */
    record Described(ImageDescription description, @Nullable ImageSize size, String model, long durationMs)
            implements ImageOutcome {
    }

    record Skipped(SkipReason reason, ImageSize size) implements ImageOutcome {
    }

    enum SkipReason {
        /** Narrower or shorter than gata.enrichment.image.min-width / min-height. */
        TOO_SMALL
    }
}