package net.peaxy.gata.intake.objectstore;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * In-memory {@link ObjectStoreService} for unit tests: upload, parse-step, and export logic can be
 * tested without containers. Integration tests use the real S3 implementation against MinIO.
 */
public class InMemoryObjectStoreService implements ObjectStoreService {

    private record Entry(byte[] data, String contentType, Instant lastModified) {
    }

    private final String bucket;
    private final Map<String, Entry> objects = new ConcurrentSkipListMap<>();
    private volatile boolean bucketExists;

    public InMemoryObjectStoreService(String bucket, boolean bucketExists) {
        this.bucket = bucket;
        this.bucketExists = bucketExists;
    }

    @Override public String bucket() { return bucket; }
    @Override public boolean bucketExists() { return bucketExists; }
    @Override public void createBucket() { bucketExists = true; }

    @Override
    public StoredObject put(String key, Supplier<InputStream> opener, long length, String contentType) {
        try (InputStream in = opener.get()) {
            byte[] data = in.readAllBytes();
            if (data.length != length) {
                throw new ObjectStoreException("Expected " + length + " bytes for " + key + " but read " + data.length);
            }
            objects.put(key, new Entry(data, contentType, Instant.now()));
            return new StoredObject(key, length, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)));
        } catch (IOException e) {
            throw new ObjectStoreException("Cannot read content for " + key, e);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public StoredObject put(String key, Path file, String contentType) {
        try {
            return put(key, () -> {
                try { return Files.newInputStream(file); } catch (IOException e) { throw new UncheckedIOException(e); }
            }, Files.size(file), contentType);
        } catch (IOException e) {
            throw new ObjectStoreException("Cannot read " + file, e);
        }
    }

    @Override
    public void putBytes(String key, byte[] data, String contentType) {
        objects.put(key, new Entry(data.clone(), contentType, Instant.now()));
    }

    @Override
    public InputStream open(String key) {
        return new ByteArrayInputStream(entry(key).data());
    }

    @Override
    public long download(String key, Path target) {
        try {
            byte[] data = entry(key).data();
            Files.write(target, data);
            return data.length;
        } catch (IOException e) {
            throw new ObjectStoreException("Cannot write " + target, e);
        }
    }

    @Override
    public Optional<ObjectInfo> head(String key) {
        Entry e = objects.get(key);
        return e == null ? Optional.empty() : Optional.of(new ObjectInfo(key, e.data().length, null, e.lastModified()));
    }

    @Override
    public void copy(String sourceKey, String targetKey) {
        objects.put(targetKey, entry(sourceKey));
    }

    @Override
    public void delete(String key) {
        objects.remove(key);
    }

    @Override
    public int deletePrefix(String prefix) {
        if (prefix == null || prefix.isBlank() || prefix.equals("/") || !prefix.endsWith("/")) {
            throw new IllegalArgumentException("deletePrefix needs a non-empty prefix ending with '/': " + prefix);
        }
        List<String> keys = objects.keySet().stream().filter(k -> k.startsWith(prefix)).toList();
        keys.forEach(objects::remove);
        return keys.size();
    }

    @Override
    public Stream<ObjectInfo> list(String prefix) {
        return objects.keySet().stream().filter(k -> k.startsWith(prefix)).map(k -> head(k).orElseThrow());
    }

    /** All stored keys, for assertions. */
    public List<String> keys() {
        return List.copyOf(objects.keySet());
    }

    private Entry entry(String key) {
        Entry e = objects.get(key);
        if (e == null) {
            throw new ObjectNotFoundException(key);
        }
        return e;
    }
}
