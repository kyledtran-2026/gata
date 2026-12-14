package net.peaxy.gata.intake.dev;

import java.util.UUID;

/** Why a development operation was refused. Sealed, so the handler's switch covers every case. */
public abstract sealed class DevEnvException extends RuntimeException
        permits DevEnvException.NotFound, DevEnvException.RunsInProgress {

    private DevEnvException(String message) {
        super(message);
    }

    /** No customer or project has the id, soft-deleted or not. */
    public static final class NotFound extends DevEnvException {
        public NotFound(String kind, UUID id) {
            super(kind + " " + id + " not found");
        }
    }

    /**
     * A worker holds a live lease on one of the runs. Deleting now would let it keep writing objects
     * under a prefix that was just cleaned, or fail mid-step on missing rows.
     */
    public static final class RunsInProgress extends DevEnvException {
        public RunsInProgress(String kind, UUID id, int runs) {
            super(kind + " " + id + " has " + runs + " run(s) being processed right now. Wait for the current step"
                    + " to finish (or the worker to stop), then try again.");
        }
    }
}
