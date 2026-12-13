package net.peaxy.gata.intake.mineru;

/**
 * Failures from MinerU, grouped by what the caller should do next. The parse step maps each type
 * to a step result with an exhaustive switch.
 */
public abstract sealed class MineruException extends RuntimeException
        permits MineruException.Unavailable, MineruException.TaskLost,
                MineruException.TaskFailed, MineruException.Protocol {

    MineruException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Connection error, timeout, HTTP 5xx or 429, result not ready, or no healthy instance. Try again later. */
    public static final class Unavailable extends MineruException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }

        public Unavailable(String message) {
            this(message, null);
        }
    }

    /**
     * The task can no longer be used: MinerU no longer knows it (expired, or the instance restarted)
     * or it did not finish within the task timeout. Forget the task id and submit again.
     */
    public static final class TaskLost extends MineruException {
        public TaskLost(String message) {
            super(message, null);
        }
    }

    /** MinerU could not parse the document. Retrying will not help. */
    public static final class TaskFailed extends MineruException {
        public TaskFailed(String message) {
            super(message, null);
        }
    }

    /** Unexpected response, such as an unknown status or a 4xx on submit. Usually a version or configuration mismatch; retrying will not help. */
    public static final class Protocol extends MineruException {
        public Protocol(String message) {
            super(message, null);
        }
    }
}
