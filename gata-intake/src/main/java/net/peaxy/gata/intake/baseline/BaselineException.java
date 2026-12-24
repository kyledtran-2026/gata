package net.peaxy.gata.intake.baseline;

import java.util.UUID;

/** A baseline request that cannot be carried out. Sealed, so {@link BaselineExceptionHandler} maps every case. */
public abstract sealed class BaselineException extends RuntimeException
        permits BaselineException.Busy, BaselineException.NoActiveSpace, BaselineException.NoLevels {

    private BaselineException(String message) {
        super(message, null, false, false);
    }

    /** 409: a build of the project is running, here or on another instance. */
    public static final class Busy extends BaselineException {
        public Busy(UUID projectId) {
            super("The baselines of project " + projectId + " are being built; GET /api/v1/projects/" + projectId
                    + "/baseline shows how far");
        }
    }

    /** 409: vectors go into the space searches use, and there is none. */
    public static final class NoActiveSpace extends BaselineException {
        public NoActiveSpace() {
            super("No embedding space is ACTIVE; register and activate one first");
        }
    }

    /** 400: {@code levels} was given without a level. Not read as all of them, because DELETE takes it too. */
    public static final class NoLevels extends BaselineException {
        public NoLevels() {
            super("levels is empty; name SIMPLE, STRUCTURE or both, or leave the parameter out for every level");
        }
    }
}
