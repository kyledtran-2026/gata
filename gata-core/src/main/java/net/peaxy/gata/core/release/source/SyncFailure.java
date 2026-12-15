package net.peaxy.gata.core.release.source;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * Why a release source or the feedback sender could not do its work, grouped by what the install
 * does about it. Sealed, so a scheduler maps every case.
 */
public sealed abstract class SyncFailure extends RuntimeException
        permits SyncFailure.Unauthorized, SyncFailure.NotFound, SyncFailure.Rejected, SyncFailure.Unavailable,
        SyncFailure.HashMismatch {

    private SyncFailure(String message, @Nullable Throwable cause) {
        super(message, cause);
    }

    /** The sync key is missing, wrong, or revoked (401). Ask for a new key; retrying will not help. */
    public static final class Unauthorized extends SyncFailure {
        public Unauthorized(String detail) {
            super("The sync key was refused: " + detail, null);
        }
    }

    /** The project or release is not there for this key (404): wrong project id, or the release was retired. */
    public static final class NotFound extends SyncFailure {
        public NotFound(String what) {
            super(what + " was not found", null);
        }
    }

    /** GATA-IN refused the request (another 4xx), for example a feedback bundle it cannot accept. */
    public static final class Rejected extends SyncFailure {

        private final int status;

        public Rejected(int status, String detail) {
            super("GATA-IN refused the request (" + status + "): " + detail, null);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    /** GATA-IN could not be reached or failed (5xx, timeout, connection cut). Try again later. */
    public static final class Unavailable extends SyncFailure {
        public Unavailable(String detail, @Nullable Throwable cause) {
            super("GATA-IN is unavailable: " + detail, cause);
        }
    }

    /** A downloaded file is not the package offered. It was deleted; fetch it again. */
    public static final class HashMismatch extends SyncFailure {
        public HashMismatch(UUID releaseId, String expected, String actual) {
            super("The package of release " + releaseId + " has SHA-256 " + actual + ", not " + expected, null);
        }
    }
}
