package net.peaxy.gata.intake.objectstore;

import java.time.Instant;

/** Metadata of a stored object. {@code key} is relative to the bucket. */
public record ObjectInfo(String key, long size, String eTag, Instant lastModified) {
}
