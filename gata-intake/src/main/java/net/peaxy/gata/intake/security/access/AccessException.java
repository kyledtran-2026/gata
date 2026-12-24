package net.peaxy.gata.intake.security.access;

/**
 * An access check failed. Sealed, so {@link AccessExceptionHandler} maps every case to a status.
 * Stack traces are not filled in: these are expected answers to bad requests, not faults.
 */
public abstract sealed class AccessException extends RuntimeException
        permits AccessException.NotFound, AccessException.Forbidden, AccessException.Disabled,
        AccessException.InvalidId {

    private AccessException(String message) {
        super(message, null, false, false);
    }

    /**
     * 404: the resource does not exist, or is outside the key's reach. The two read the same, so a
     * key cannot learn what exists outside its scope.
     */
    public static final class NotFound extends AccessException {
        public NotFound(ResourceType type, Object id) {
            super(type.label() + " " + id + " not found");
        }
    }

    /** 403: the key may know the resource but not do this to it. */
    public static final class Forbidden extends AccessException {
        public Forbidden(String reason) {
            super(reason);
        }
    }

    /** 409: the customer or project that owns the resource is disabled, so nothing below it can be changed. */
    public static final class Disabled extends AccessException {
        public Disabled(ResourceType owner, Object id) {
            super(owner.label() + " " + id + " is disabled; enable it first");
        }
    }

    /** 400: a path variable that should hold an id does not. */
    public static final class InvalidId extends AccessException {
        public InvalidId(String param, String value) {
            super(param + " must be a UUID, not " + (value.length() > 64 ? value.substring(0, 64) + "..." : value));
        }
    }
}
