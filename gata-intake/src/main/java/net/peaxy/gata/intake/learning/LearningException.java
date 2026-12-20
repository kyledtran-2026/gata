package net.peaxy.gata.intake.learning;

import java.util.UUID;

/**
 * Why a learning request cannot be served. Sealed, so {@link LearningExceptionHandler} maps every
 * case to a status.
 */
public sealed abstract class LearningException extends RuntimeException
        permits LearningException.NotFound, LearningException.Conflict, LearningException.NotReady,
        LearningException.Invalid {

    private LearningException(String message) {
        super(message);
    }

    /** The session, its project, or a sample does not exist. 404. */
    public static final class NotFound extends LearningException {
        public NotFound(String message) {
            super(message);
        }

        public static NotFound session(UUID sessionId) {
            return new NotFound("Learning session " + sessionId + " not found");
        }

        public static NotFound project(UUID projectId) {
            return new NotFound("Project " + projectId + " not found");
        }
    }

    /**
     * The request clashes with the session's or the project's state: a second open session, a
     * closed session changed, the hold point changed while a session owns it. 409.
     */
    public static final class Conflict extends LearningException {
        public Conflict(String message) {
            super(message);
        }
    }

    /** The session cannot do this yet, for example analyze before two samples are parsed. 409. */
    public static final class NotReady extends LearningException {
        public NotReady(String message) {
            super(message);
        }
    }

    /** The request itself is wrong: a document of another project, an empty list. 400. */
    public static final class Invalid extends LearningException {
        public Invalid(String message) {
            super(message);
        }
    }
}
