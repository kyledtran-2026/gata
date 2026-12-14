package net.peaxy.gata.intake.source;

import java.util.UUID;

/**
 * Problems with sources, syncs and document lifecycle. Sealed, so the exception handler maps every
 * case to a status with an exhaustive switch.
 */
public sealed abstract class SourceException extends RuntimeException
        permits SourceException.NotFound, SourceException.ProjectNotFound, SourceException.DocumentNotFound,
        SourceException.SyncNotFound, SourceException.Misconfigured, SourceException.ListingFailed,
        SourceException.FetchFailed, SourceException.SyncInProgress, SourceException.InvalidState,
        SourceException.RunsInProgress {

    private SourceException(String message) {
        super(message);
    }

    private SourceException(String message, Throwable cause) {
        super(message, cause);
    }

    public static final class NotFound extends SourceException {
        public NotFound(UUID sourceId) {
            super("Source " + sourceId + " not found");
        }
    }

    public static final class ProjectNotFound extends SourceException {
        public ProjectNotFound(UUID projectId) {
            super("Project " + projectId + " not found");
        }
    }

    public static final class DocumentNotFound extends SourceException {
        public DocumentNotFound(UUID documentId) {
            super("Document " + documentId + " not found");
        }
    }

    public static final class SyncNotFound extends SourceException {
        public SyncNotFound(UUID syncId) {
            super("Sync " + syncId + " not found");
        }
    }

    /** A source's type, config, credential or interval is not usable; the message names what. */
    public static final class Misconfigured extends SourceException {
        public Misconfigured(String message) {
            super(message);
        }
    }

    /** The source could not be listed completely. Nothing is retired. */
    public static final class ListingFailed extends SourceException {
        public ListingFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** One item could not be fetched. The sync counts it as failed and carries on. */
    public static final class FetchFailed extends SourceException {
        public FetchFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class SyncInProgress extends SourceException {
        public SyncInProgress(UUID sourceId) {
            super("Source " + sourceId + " is being synced; try again when that sync has finished");
        }
    }

    /** The operation does not fit the source or document, for example deleting the upload source. */
    public static final class InvalidState extends SourceException {
        public InvalidState(String message) {
            super(message);
        }
    }

    /** A purge would delete runs a worker is processing. */
    public static final class RunsInProgress extends SourceException {
        public RunsInProgress(UUID documentId, int runs) {
            super("Document " + documentId + " has " + runs + " run(s) being processed; purge it when they have finished");
        }
    }
}
