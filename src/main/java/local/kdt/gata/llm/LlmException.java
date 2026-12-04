package local.kdt.gata.llm;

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
    public static final class Rejected extends LlmException {
        public Rejected(String message, Throwable cause) {
            super(message, cause);
        }

        public Rejected(String message) {
            this(message, null);
        }
    }
}
