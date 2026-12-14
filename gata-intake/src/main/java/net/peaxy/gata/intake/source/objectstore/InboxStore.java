package net.peaxy.gata.intake.source.objectstore;

import net.peaxy.gata.intake.objectstore.ObjectStoreService;

/**
 * The source inbox bucket. A type of its own rather than a second {@link ObjectStoreService} bean,
 * so every existing injection of {@code ObjectStoreService} keeps meaning GATA's own bucket and
 * only code that asks for the inbox can reach it.
 */
public record InboxStore(ObjectStoreService store) implements AutoCloseable {

    public String bucket() {
        return store.bucket();
    }

    /** Spring calls this on shutdown (an inferred destroy method), closing the inbox's S3 client. */
    @Override
    public void close() {
        if (store instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                throw new IllegalStateException("Cannot close the store of inbox bucket " + bucket(), e);
            }
        }
    }
}
