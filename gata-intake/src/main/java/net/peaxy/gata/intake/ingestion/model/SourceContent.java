package net.peaxy.gata.intake.ingestion.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * An item's content and what its source says about it beyond the stored fields.
 *
 * @param size     bytes, or -1 when the source does not know (the content is then spooled to a
 *                 temporary file first, because an object store upload needs the length)
 * @param metadata stored with the version as gata_document_versions.source_metadata; values must
 *                 be JSON-serializable
 */
public record SourceContent(long size, ContentSupplier content, Map<String, Object> metadata) {

    public static final long UNKNOWN_SIZE = -1;

    public SourceContent {
        Objects.requireNonNull(content, "content");
        if (size < UNKNOWN_SIZE) {
            throw new IllegalArgumentException("size must be -1 (unknown) or at least 0: " + size);
        }
        // LinkedHashMap rather than Map.copyOf: connectors may report null values, and order helps reading.
        metadata = metadata == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }
}
