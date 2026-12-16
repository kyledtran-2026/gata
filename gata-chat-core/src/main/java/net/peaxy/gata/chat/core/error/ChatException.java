package net.peaxy.gata.chat.core.error;

import org.jspecify.annotations.Nullable;

/**
 * Root of every failure GATA-CHAT reports to a caller, grouped by what the caller can do about it.
 *
 * <p>The root is sealed over the categories, so an application maps them to its protocol (HTTP
 * statuses in {@code gata-chat-onprem}) with one exhaustive switch, and a new category does not
 * compile until it is mapped. The categories are open: a feature adds its own failure by extending
 * the category it belongs to, and needs no new mapping.
 *
 * <p>Messages are shown to the caller. They never contain credentials, SQL or file system paths.
 */
public abstract sealed class ChatException extends RuntimeException {

    private ChatException(String message, @Nullable Throwable cause) {
        super(message, cause);
    }

    /** The request itself is wrong; sending it again unchanged fails again. */
    public static non-sealed class InvalidRequest extends ChatException {
        public InvalidRequest(String message) {
            super(message, null);
        }
    }

    /** The operation needs an identified user, and the request has none. */
    public static non-sealed class NotSignedIn extends ChatException {
        public NotSignedIn(String message) {
            super(message, null);
        }
    }

    /** The caller is known and may know the resource, but may not do this to it. */
    public static non-sealed class Forbidden extends ChatException {
        public Forbidden(String message) {
            super(message, null);
        }
    }

    /**
     * The resource does not exist, or is in a project the caller has no grant for. Both use this
     * category with the same wording, so a caller cannot learn what exists outside their projects.
     */
    public static non-sealed class NotFound extends ChatException {
        public NotFound(String message) {
            super(message, null);
        }
    }

    /** The current state does not allow the operation, such as a second load of the same project. */
    public static non-sealed class Conflict extends ChatException {
        public Conflict(String message) {
            super(message, null);
        }
    }

    /** Something GATA-CHAT depends on (a model server, the object store) does not answer. Try again later. */
    public static non-sealed class Unavailable extends ChatException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
