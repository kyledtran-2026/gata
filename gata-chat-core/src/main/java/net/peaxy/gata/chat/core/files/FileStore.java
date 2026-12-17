package net.peaxy.gata.chat.core.files;

import net.peaxy.gata.chat.core.error.ChatException;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;

/**
 * The files of loaded releases, each named by the SHA-256 of its content. Releases of a project share
 * most of their files, and the same content is stored once. A stored file never changes, so a reader
 * can cache it without limit.
 *
 * <p>The store does not know which release uses a file; {@code ReleaseStore} does.
 *
 * <p>Every method throws {@link ChatException.Unavailable} when the storage does not answer.
 */
public interface FileStore {

    /** A file's content, opened again when a transfer has to be repeated. */
    @FunctionalInterface
    interface Content {
        InputStream open() throws IOException;
    }

    boolean contains(String sha256);

    /**
     * Stores a file, or replaces it with the same content.
     *
     * @param sha256 the hash of the content, which the caller has checked
     * @param size   its length in bytes
     */
    void put(String sha256, long size, Content content);

    /** Deletes files; a hash that is not stored is ignored. */
    void delete(Collection<String> sha256s);
}
