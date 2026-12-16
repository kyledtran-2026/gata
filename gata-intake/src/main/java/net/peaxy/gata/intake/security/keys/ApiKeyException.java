package net.peaxy.gata.intake.security.keys;

/**
 * A key administration request that cannot be carried out. Sealed, so
 * {@link ApiKeyExceptionHandler} maps every case to a status. A missing key is
 * {@code AccessException.NotFound} and an escalation attempt {@code AccessException.Forbidden}, so
 * they read exactly like every other 404 and 403.
 */
public abstract sealed class ApiKeyException extends RuntimeException
        permits ApiKeyException.Invalid, ApiKeyException.TitleTaken, ApiKeyException.Revoked {

    private ApiKeyException(String message) {
        super(message, null, false, false);
    }

    /** 400: a field is missing, too long, malformed, or out of range. */
    public static final class Invalid extends ApiKeyException {
        public Invalid(String message) {
            super(message);
        }
    }

    /** 409: another key of the customer that is not revoked has this title. */
    public static final class TitleTaken extends ApiKeyException {
        public TitleTaken(String title) {
            super("Another key of this customer is titled '" + title + "'; titles of keys that are not revoked are unique");
        }
    }

    /** 409: a revoked key cannot be changed, so its history ends with its revocation. */
    public static final class Revoked extends ApiKeyException {
        public Revoked(Object keyId) {
            super("API key " + keyId + " is revoked and cannot be changed");
        }
    }
}
