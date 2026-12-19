package net.peaxy.gata.intake.enrichment.image;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Result of {@link ImageDescriber#describe}. Sealed so callers handle every case with an exhaustive
 * switch: a skipped image still gets a row in step 300 (marked as skipped), it just has no description.
 *
 * <p>A model answer that cannot be used (cut off at max-tokens, invalid JSON) is an outcome,
 * {@link Failed}, so its cost is stored with the image like a description's. A model server that
 * cannot be reached is not: it is thrown as {@code LlmException.Unavailable}, so the pipeline's
 * retry handling decides what happens, the same as for every other model call.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "outcome")
@JsonSubTypes({
        @JsonSubTypes.Type(value = ImageOutcome.Described.class, name = "described"),
        @JsonSubTypes.Type(value = ImageOutcome.Skipped.class, name = "skipped"),
        @JsonSubTypes.Type(value = ImageOutcome.Failed.class, name = "failed")})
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

    /**
     * @param error        why the answer could not be used
     * @param durationMs   time spent in the model calls, the retry after a cut-off included
     * @param outputTokens tokens the model generated in its last call, when the server reported them;
     *                     max-tokens itself for a cut-off
     * @param calls        the calls that failed, in order, stored in gata_llm_failures with the image;
     *                     left out of JSON, because a call holds the whole request
     */
    record Failed(String error, @Nullable ImageSize size, String model, long durationMs,
                  @Nullable Integer outputTokens, @JsonIgnore List<FailedCall> calls) implements ImageOutcome {

        public Failed {
            calls = List.copyOf(calls);
        }

        /** A failure without recorded calls, for tests and callers that made none. */
        public Failed(String error, @Nullable ImageSize size, String model, long durationMs,
                      @Nullable Integer outputTokens) {
            this(error, size, model, durationMs, outputTokens, List.of());
        }
    }

    /** Why an image was not sent to the model (gata_images.skip_reason). */
    @Catalogued(name = "imageSkipReason", description = "Why step 300 did not send an image to the vision model.",
            columns = "gata_images.skip_reason")
    enum SkipReason implements CodedValue {

        TOO_SMALL("Too small",
                "Narrower or shorter than gata.enrichment.image.min-width or min-height, so too small to describe.");

        private final String label;
        private final String description;

        SkipReason(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }
}
