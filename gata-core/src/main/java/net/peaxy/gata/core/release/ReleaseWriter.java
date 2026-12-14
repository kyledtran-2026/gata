package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;

/**
 * Writes a release package (format section 3). Entries go in first, as streams; the manifest goes
 * last, built from {@link #entries()}, because it lists every other entry's size and hash.
 *
 * <pre>{@code
 * try (ReleaseWriter w = ReleaseWriter.create(file)) {
 *     w.writeJson(PackagePaths.PROJECT, project);
 *     long chunks = w.writeNdjson(PackagePaths.CHUNKS, chunkStream);
 *     w.writeVectors(PackagePaths.CONTENT_VECTORS, dimension, vectorIterator);
 *     ...
 *     w.finish(manifestBuiltFrom(w.entries()), signerOrNull);
 * }
 * }</pre>
 */
public final class ReleaseWriter extends PackageWriter {

    public ReleaseWriter(OutputStream out) {
        super(out);
    }

    /** Creates the package file; refuses to overwrite one. */
    public static ReleaseWriter create(Path file) throws IOException {
        return new ReleaseWriter(newFile(file));
    }

    /** Writes {@code manifest.json}; it must list exactly the entries written. Returns its bytes. */
    public byte[] writeManifest(ReleaseManifest manifest) throws IOException {
        return writeManifest(manifest, manifest.files());
    }

    /** Writes the manifest and, when a signer is given, {@code manifest.sig}. */
    public void finish(ReleaseManifest manifest, @Nullable ManifestSigner signer) throws IOException {
        finish(manifest, manifest.files(), signer);
    }
}
