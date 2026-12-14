package net.peaxy.gata.intake.objectstore;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The only way GATA reads and writes objects. Keys are relative to the configured bucket and are
 * built with {@link ObjectKeys}. Implementations use standard S3 operations only.
 *
 * <p>Errors are unchecked: {@link ObjectNotFoundException} for a missing key, {@link ObjectStoreException}
 * for everything else.
 */
public interface ObjectStoreService {

    /** The configured bucket. */
    String bucket();

    /** Whether the bucket exists and is reachable with the configured credentials. */
    boolean bucketExists();

    /** Creates the bucket; succeeds if it already exists. */
    void createBucket();

    /**
     * Streams {@code length} bytes to {@code key} and returns their SHA-256.
     *
     * @param opener opens a new stream over the content; may be called more than once if the
     *               upload is retried, so it must return the same bytes each time
     */
    StoredObject put(String key, Supplier<InputStream> opener, long length, String contentType);

    /** Uploads a local file. */
    StoredObject put(String key, Path file, String contentType);

    /** Uploads a small in-memory value, such as a {@code _meta.json} file. */
    void putBytes(String key, byte[] data, String contentType);

    /** Opens the object for reading. The caller closes the stream. */
    InputStream open(String key);

    /** Copies the object to a local file, replacing the file if it exists. Returns the size. */
    long download(String key, Path target);

    /** Metadata of the object, or empty if it does not exist. */
    Optional<ObjectInfo> head(String key);

    /** Server-side copy within the bucket (objects up to 5 GiB). */
    void copy(String sourceKey, String targetKey);

    /** Deletes the object. Succeeds if it does not exist. */
    void delete(String key);

    /**
     * Deletes every object under the prefix and returns how many were deleted. The prefix must be
     * non-empty and end with "/", so a mistake cannot empty the bucket.
     */
    int deletePrefix(String prefix);

    /** Every object under the prefix, at any depth, in key order. Close the stream when done. */
    Stream<ObjectInfo> list(String prefix);
}
