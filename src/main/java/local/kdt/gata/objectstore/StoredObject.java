package local.kdt.gata.objectstore;

/** Result of an upload: the key, the number of bytes written, and their SHA-256 (lowercase hex). */
public record StoredObject(String key, long size, String sha256) {
}
