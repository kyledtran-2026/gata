package net.peaxy.gata.core.release.feedback;

import net.peaxy.gata.core.release.ManifestSigner;
import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.PackageWriter;
import net.peaxy.gata.core.release.ReleaseFormat;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Writes a feedback bundle (format section 7). GATA-CHAT collects records, writes a bundle with
 * {@link #write}, and deletes the records once GATA-IN confirms the bundle; sending the same
 * bundle twice changes nothing there, so a lost confirmation is safe to retry.
 */
public final class FeedbackWriter extends PackageWriter {

    private FeedbackWriter(OutputStream out) {
        super(out);
    }

    public static FeedbackWriter create(Path file) throws IOException {
        return new FeedbackWriter(newFile(file));
    }

    /**
     * Writes a whole bundle: the records, then the manifest built from them, then the signature
     * when a signer is given.
     *
     * @param file      the bundle file to create; name it {@link FeedbackManifest#fileName()}
     * @param projectId the project every record's release belongs to
     * @return the manifest written
     */
    public static FeedbackManifest write(Path file, UUID bundleId, UUID projectId, FeedbackManifest.Producer producer,
                                         List<FeedbackRecord> records, Instant createdAt,
                                         @Nullable ManifestSigner signer) throws IOException {
        Set<UUID> releases = new LinkedHashSet<>();
        records.forEach(r -> releases.add(r.releaseId()));
        try (FeedbackWriter w = create(file)) {
            w.writeNdjson(PackagePaths.FEEDBACK, records.stream());
            FeedbackManifest manifest = new FeedbackManifest(ReleaseFormat.FEEDBACK, ReleaseFormat.VERSION, bundleId,
                    projectId, createdAt, producer, new ArrayList<>(releases), records.size(), w.entries());
            w.finish(manifest, signer);
            return manifest;
        }
    }

    /** Writes the manifest and, when a signer is given, {@code manifest.sig}. */
    public void finish(FeedbackManifest manifest, @Nullable ManifestSigner signer) throws IOException {
        finish(manifest, manifest.files(), signer);
    }
}
