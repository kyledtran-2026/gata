package net.peaxy.gata.intake.embedding;

/** Embedding failures, grouped by what the caller should do. */
public abstract sealed class EmbeddingException extends RuntimeException
        permits EmbeddingException.Unavailable, EmbeddingException.Rejected {

    EmbeddingException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Connection error, timeout, HTTP 429 or 5xx, after all retries. Try again later. */
    public static final class Unavailable extends EmbeddingException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * The request or the configuration is wrong: a 4xx (for example input longer than the model's
     * limit or an unknown model), an unreadable response, or vectors of the wrong length.
     * Retrying will not help.
     */
    public static final class Rejected extends EmbeddingException {
        public Rejected(String message, Throwable cause) {
            super(message, cause);
        }

        public Rejected(String message) {
            this(message, null);
        }
    }
}
