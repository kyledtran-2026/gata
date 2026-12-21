package net.peaxy.gata.intake.questions.read;

/**
 * A request for stored questions that cannot be answered. Sealed, so
 * {@link QuestionReadExceptionHandler} maps every case to a status with an exhaustive switch.
 * Stack traces are not filled in: these are answers to requests, not faults.
 */
public abstract sealed class QuestionReadException extends RuntimeException
        permits QuestionReadException.NotFound, QuestionReadException.Invalid {

    private QuestionReadException(String message) {
        super(message, null, false, false);
    }

    /** 404: the project or document is gone, or the document has no completed run to default to. */
    public static final class NotFound extends QuestionReadException {
        public NotFound(String message) {
            super(message);
        }
    }

    /**
     * 400: a parameter out of range, an unknown kind, a cursor this API did not issue, or a run or
     * document that does not belong to the one in the path. The message names the parameter.
     */
    public static final class Invalid extends QuestionReadException {
        public Invalid(String message) {
            super(message);
        }
    }
}
