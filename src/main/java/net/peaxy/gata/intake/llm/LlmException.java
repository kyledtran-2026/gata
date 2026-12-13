package net.peaxy.gata.intake.llm;

import org.jspecify.annotations.Nullable;

/**
 * Failures from an OpenAI-compatible model server (chat, vision, or embeddings), grouped by what
 * the caller should do. Pipeline steps map them with an exhaustive switch.
 */
public abstract sealed class LlmException extends RuntimeException
        permits LlmException.Unavailable, LlmException.Rejected {

    LlmException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Connection error, timeout, HTTP 429 or 5xx, after all retries. Try again later. */
    public static final class Unavailable extends LlmException {
        public Unavailable(String message, Throwable cause) {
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
