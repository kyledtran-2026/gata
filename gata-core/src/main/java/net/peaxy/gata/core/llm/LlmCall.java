package net.peaxy.gata.core.llm;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * One model call as it happened: where it went, the request body as sent, and what came back. It
 * is what a failure record stores, so anyone can send the same request again, to the same model
 * or another one.
 *
 * <p>In core because {@link LlmException} carries it, and both GATA-IN and GATA-CHAT see the same
 * exceptions.
 *
 * @param server   base URL of the server, including /v1
 * @param path     request path under it, for example /chat/completions
 * @param request  the body as sent, every field included (seed and temperature of a retry too).
 *                 Inline images are replaced by {@link CapturedImage#placeholder()}s; see
 *                 {@code images}. A tree built for this record alone: read it, don't change it.
 * @param images   the images the placeholders stand for, in the order they appear
 * @param response what came back; null when nothing did (timeout, connection error, HTTP error)
 * @param duration from sending the request to having the response or the error
 */
public record LlmCall(URI server, String path, JsonNode request, List<CapturedImage> images,
                      @Nullable CallResponse response, Duration duration) {

    public LlmCall {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(request, "request");
        images = List.copyOf(images);
        Objects.requireNonNull(duration, "duration");
    }

    /**
     * The first choice of a /chat/completions answer, kept whole.
     *
     * @param finishReason     "stop", "length" (cut off at max_tokens), ...; null when the answer had no choice
     * @param promptTokens     as the server reported them; null without usage
     * @param completionTokens generated tokens, reasoning included; null without usage
     * @param content          the answer text, untrimmed. Bounded by the call's max_tokens, so a
     *                         runaway generation is kept in full: its end is what shows the loop.
     * @param reasoningContent thinking the server returned apart from the answer; null when none
     */
    public record CallResponse(@Nullable String finishReason, @Nullable Integer promptTokens,
                               @Nullable Integer completionTokens, @Nullable String content,
                               @Nullable String reasoningContent) {
    }

    /**
     * An image sent inline as a base64 data URL, recorded without its data. A vision request can
     * carry tens of megabytes of base64, which does not compress; the record keeps a placeholder in
     * its place and this digest, and whoever stores the call maps the digest to where the image is kept.
     *
     * @param placeholder what stands in the recorded request in place of the data URL
     * @param sha256      SHA-256 of the image bytes, lowercase hex
     * @param mimeType    for example image/png, needed to rebuild the data URL
     * @param bytes       size of the image
     */
    public record CapturedImage(String placeholder, String sha256, String mimeType, long bytes) {

        public static final String PREFIX = "gata-image:sha256:";

        public static CapturedImage of(String sha256, String mimeType, long bytes) {
            return new CapturedImage(PREFIX + sha256, sha256, mimeType, bytes);
        }
    }
}
