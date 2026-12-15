package net.peaxy.gata.intake.release;

import java.util.UUID;

/**
 * Why a release request cannot be served. Sealed, so the exception handler maps every case.
 * Package format problems are core's {@code ReleaseException}.
 */
public sealed abstract class ReleaseApiException extends RuntimeException
        permits ReleaseApiException.NotFound, ReleaseApiException.ProjectNotFound, ReleaseApiException.DocumentNotFound,
        ReleaseApiException.Blocked, ReleaseApiException.InvalidState, ReleaseApiException.Invalid,
        ReleaseApiException.NoActiveSpace {

    private ReleaseApiException(String message) {
        super(message);
    }

    public static final class NotFound extends ReleaseApiException {
        public NotFound(UUID releaseId) {
            super("Release " + releaseId + " not found");
        }
    }

    public static final class ProjectNotFound extends ReleaseApiException {
        public ProjectNotFound(UUID projectId) {
            super("Project " + projectId + " not found");
        }
    }

    public static final class DocumentNotFound extends ReleaseApiException {
        public DocumentNotFound(UUID documentId) {
            super("Document " + documentId + " not found");
        }
    }

    /** The release cannot be built as asked; the message names the documents and what to do. */
    public static final class Blocked extends ReleaseApiException {
        public Blocked(String message) {
            super(message);
        }
    }

    /** The release is not in a state that allows the operation, or a build of the project is running. */
    public static final class InvalidState extends ReleaseApiException {
        public InvalidState(String message) {
            super(message);
        }
    }

    /** The request itself is wrong: an unknown channel, an unreadable evaluation set. */
    public static final class Invalid extends ReleaseApiException {
        public Invalid(String message) {
            super(message);
        }
    }

    public static final class NoActiveSpace extends ReleaseApiException {
        public NoActiveSpace() {
            super("No embedding space is ACTIVE; a release carries the ACTIVE space's vectors");
        }
    }
}
