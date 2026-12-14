package net.peaxy.gata.core.release.feedback;

import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.PackageReader;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseFormat;
import net.peaxy.gata.core.release.ReleaseJson;

import java.io.IOException;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * An open feedback bundle. {@link net.peaxy.gata.core.release.ManifestVerifier} checks its
 * signature and {@link FeedbackValidator} its records before GATA-IN imports anything.
 */
public final class FeedbackBundle extends PackageReader {

    private final FeedbackManifest manifest;

    private FeedbackBundle(Opened opened, FeedbackManifest manifest) {
        super(opened);
        this.manifest = manifest;
    }

    /**
     * @throws ReleaseException.Corrupt     not a zip, an unsafe entry name, no or an unreadable manifest
     * @throws ReleaseException.Unsupported a release package or another format, or an unknown major version
     */
    public static FeedbackBundle open(Path file) throws IOException {
        Opened opened = openZip(file, ReleaseFormat.FEEDBACK, "feedback bundle");
        try {
            return new FeedbackBundle(opened,
                    ReleaseJson.read(PackagePaths.MANIFEST, opened.manifestBytes(), FeedbackManifest.class));
        } catch (RuntimeException e) {
            opened.zip().close();
            throw e;
        }
    }

    public FeedbackManifest manifest() {
        return manifest;
    }

    /** The records, in order. Close the stream. */
    public Stream<FeedbackRecord> records() throws IOException {
        return records(PackagePaths.FEEDBACK, FeedbackRecord.class);
    }
}
