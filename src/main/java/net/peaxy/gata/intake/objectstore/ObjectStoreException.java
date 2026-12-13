package net.peaxy.gata.intake.objectstore;

/** Any object store failure other than a missing object. Unchecked, with the key or prefix in the message. */
public class ObjectStoreException extends RuntimeException {
    public ObjectStoreException(String message, Throwable cause) {
        super(message, cause);
    }

    public ObjectStoreException(String message) {
        super(message);
    }
}
