package net.peaxy.gata.intake.release;

import org.jspecify.annotations.Nullable;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Base64;

/**
 * Responses that serve a release's manifest and package, shared by the administrative and the sync
 * API. A package is served with its SHA-256 as ETag, answers If-None-Match with 304, and honours a
 * single byte range, so an interrupted download of a large package resumes where it stopped.
 */
public final class PackageResponses {

    /** The signature header: base64 of manifest.sig, which is JSON and may not fit a header as it is. */
    public static final String SIGNATURE_HEADER = "X-Gata-Signature";
    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");

    private PackageResponses() {
    }

    public static ResponseEntity<byte[]> manifest(ReleaseRepository.ManifestBytes m) {
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON);
        if (m.signature() != null) {
            ok.header(SIGNATURE_HEADER, Base64.getEncoder().encodeToString(m.signature()));
        }
        return ok.body(m.manifest());
    }

    public static ResponseEntity<Resource> download(ReleaseService releases, ReleaseRow row, @Nullable String rangeHeader,
                                                    @Nullable String ifNoneMatch) {
        if (row.packageKey() == null || row.packageSize() == null || row.packageSha256() == null) {
            throw new ReleaseApiException.InvalidState("Release " + row.id() + " has no package (" + row.status() + ")");
        }
        String etag = "\"" + row.packageSha256() + "\"";
        if (ifNoneMatch != null && (ifNoneMatch.contains(etag) || ifNoneMatch.strip().equals("*"))) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).build();
        }
        long size = row.packageSize();
        ByteRange range;
        try {
            range = ByteRange.parse(rangeHeader, size);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + size).build();
        }
        InputStream in = releases.openPackage(row);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(range == null ? HttpStatus.OK : HttpStatus.PARTIAL_CONTENT)
                .contentType(ZIP)
                .eTag(etag)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(row.fileName()).build().toString());
        if (range == null) {
            return response.contentLength(size).body(new InputStreamResource(in));
        }
        try {
            // The object store streams from the start; skipping is a read, not a seek, but it keeps
            // ObjectStoreService free of ranged reads, and a resume is rare.
            in.skipNBytes(range.first());
        } catch (IOException e) {
            closeQuietly(in);
            throw new UncheckedIOException(e);
        }
        return response.contentLength(range.length())
                .header(HttpHeaders.CONTENT_RANGE, "bytes " + range.first() + "-" + range.last() + "/" + size)
                .body(new InputStreamResource(new Limited(in, range.length())));
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // Already failing.
        }
    }

    /** At most {@code remaining} bytes of a stream, so a range ends where it should. */
    private static final class Limited extends java.io.FilterInputStream {

        private long remaining;

        Limited(InputStream in, long remaining) {
            super(in);
            this.remaining = remaining;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int b = super.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int n = super.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }
    }
}
