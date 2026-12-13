package net.peaxy.gata.intake.mineru;

import java.io.InputStream;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * A document to send to MinerU.
 *
 * @param filename      name sent to MinerU; characters outside {@code [A-Za-z0-9._-]} are replaced
 * @param contentType   detected content type, for example {@code application/pdf}
 * @param contentLength exact size in bytes; sent as Content-Length
 * @param opener        opens a new stream over the content, for example from the object store.
 *                      Called once per request, so a retried submission reads the file again.
 */
public record ParseSource(String filename, String contentType, long contentLength, Supplier<InputStream> opener) {

    public ParseSource {
        Objects.requireNonNull(filename, "filename");
        Objects.requireNonNull(opener, "opener");
        if (contentType == null || contentType.isBlank() || contentType.indexOf('\r') >= 0 || contentType.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Invalid content type: " + contentType);
        }
        if (contentLength <= 0) {
            throw new IllegalArgumentException("contentLength must be positive: " + contentLength);
        }
    }
}
