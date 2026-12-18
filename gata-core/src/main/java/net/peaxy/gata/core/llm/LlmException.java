package net.peaxy.gata.core.llm;

import org.jspecify.annotations.Nullable;

/**
 * Failures from an OpenAI-compatible model server (chat, vision, or embeddings), grouped by what
 * the caller should do. Pipeline steps map them with an exhaustive switch.
 *
 * <p>A failure of a chat or vision call carries the {@link LlmCall}: the request as sent and what
 * came back, so it can be stored and sent again. Embedding failures carry none.
 */
public abstract sealed class LlmException extends RuntimeException
        permits LlmException.Unavailable, LlmException.Rejected {

    /** Transient: an LlmCall is not serializable, and nothing serializes these exceptions. */
    private transient @Nullable LlmCall call;

    LlmException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * Attaches the call that failed. Set once, by the code that made the call; a second attach
     * keeps the first, which is the closer one. A null call is ignored, so a rethrow can pass on
     * whatever the original had. Returns this, so {@code throw e.attach(call)} throws the
     * exception's own type.
     */
    public final LlmException attach(@Nullable LlmCall call) {
        if (this.call == null) {
            this.call = call;
        }
        return this;
    }

    /** The call that failed; null for embedding calls and for failures that never reached a server. */
    public final @Nullable LlmCall call() {
        return call;
    }

    /** Connection error, timeout, HTTP 429 or 5xx, after all retries. Try again later. */
    public static sealed class Unavailable extends LlmException permits TimedOut {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * No answer within a time limit: GATA's request-timeout, or a gateway's (HTTP 504). An
     * Unavailable, so callers that treat every unavailability alike need no change, but kept apart
     * because the cause is often the request, not the server: a long input, or a model generating
     * far past its usual length. The client does not retry it, since the same request would wait
     * as long again. Callers that work through many items can record the item as failed and go on.
     */
    public static final class TimedOut extends Unavailable {
        public TimedOut(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * The request, the response, or the configuration is wrong: a 4xx (input too long, unknown
     * model), an unreadable or empty response, output cut off at max-tokens, invalid JSON, or
     * vectors of the wrong length. Retrying the same request will not help.
     */
    public static sealed class Rejected extends LlmException permits Truncated {
        public Rejected(String message, Throwable cause) {
            super(message, cause);
        }

        public Rejected(String message) {
            this(message, null);
        }
    }

    /**
     * The output reached max-tokens and is incomplete. A Rejected, so callers that treat every
     * rejection alike need no change, but kept apart because it has a remedy the others do not:
     * models fall into repetition loops on one sampling path, so the same request with another
     * seed usually finishes.
     */
    public static final class Truncated extends Rejected {

        private final @Nullable Integer outputTokens;

        public Truncated(String message) {
            this(message, null);
        }

        /** @param outputTokens tokens the model generated before it was cut off, as the server reports them */
        public Truncated(String message, @Nullable Integer outputTokens) {
            super(message);
            this.outputTokens = outputTokens;
        }

        /** Tokens generated before the cut-off; null when the server did not report usage. */
        public @Nullable Integer outputTokens() {
            return outputTokens;
        }
    }
}
