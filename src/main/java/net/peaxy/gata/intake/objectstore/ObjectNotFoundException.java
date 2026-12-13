package net.peaxy.gata.intake.objectstore;

/** The requested key does not exist. */
public class ObjectNotFoundException extends ObjectStoreException {
    public ObjectNotFoundException(String key) {
        super("Object not found: " + key);
    }
}
