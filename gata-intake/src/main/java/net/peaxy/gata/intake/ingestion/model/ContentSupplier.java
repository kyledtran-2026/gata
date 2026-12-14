package net.peaxy.gata.intake.ingestion.model;

import java.io.IOException;
import java.io.InputStream;

/**
 * Opens an item's content. May be called more than once (content-type detection, then the upload
 * to the object store, and again if that upload is retried), so every call returns the same bytes.
 */
@FunctionalInterface
public interface ContentSupplier {
    InputStream open() throws IOException;
}
