package net.peaxy.gata.core.release.feedback;

import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseFormat;
import net.peaxy.gata.core.release.ReleaseManifest.FeedbackScale;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Checks a feedback bundle before GATA-IN imports it: every entry against the manifest, every
 * release against what GATA-IN built, and every record against its release. Stops at the first
 * problem. Whether each result's chunk key still resolves is GATA-IN's import's to check, against
 * its database.
 */
public final class FeedbackValidator {

    /** What GATA-IN knows of a release it built. */
    public record KnownRelease(UUID projectId, String spaceFingerprint, FeedbackScale feedbackScale) {
    }

    /** Finds a release GATA-IN built; empty when it built none with this id. */
    @FunctionalInterface
    public interface ReleaseLookup {
        Optional<KnownRelease> find(UUID releaseId);
    }

    private FeedbackValidator() {
    }

    /**
     * @return the manifest, now known to describe the bundle
     * @throws ReleaseException.UnknownRelease a release GATA-IN did not build, or one of another project
     * @throws ReleaseException.Corrupt        anything else that does not hold, naming the entry and line
     */
    public static FeedbackManifest validate(FeedbackBundle bundle, ReleaseLookup lookup) throws IOException {
        FeedbackManifest manifest = bundle.manifest();
        if (!ReleaseFormat.VERSION.canRead(manifest.formatVersion())) {
            throw new ReleaseException.Unsupported("Feedback format " + manifest.formatVersion() + " is not readable");
        }
        if (manifest.files().stream().noneMatch(f -> f.path().equals(PackagePaths.FEEDBACK))) {
            throw new ReleaseException.Corrupt(PackagePaths.FEEDBACK, "every feedback bundle has this entry");
        }
        Map<UUID, KnownRelease> releases = new HashMap<>();
        for (UUID id : manifest.releases()) {
            KnownRelease known = lookup.find(id).orElseThrow(() ->
                    new ReleaseException.UnknownRelease(id, "was not built by this GATA-IN"));
            if (!known.projectId().equals(manifest.projectId())) {
                throw new ReleaseException.UnknownRelease(id, "belongs to another project than the bundle's "
                        + manifest.projectId());
            }
            releases.put(id, known);
        }
        bundle.checkFiles(manifest.files());

        Set<UUID> ids = new HashSet<>();
        Set<UUID> used = new HashSet<>();
        long n = 0;
        try (Stream<FeedbackRecord> records = bundle.records()) {
            for (Iterator<FeedbackRecord> it = records.iterator(); it.hasNext(); ) {
                FeedbackRecord r = it.next();
                String where = PackagePaths.FEEDBACK + ":" + ++n;
                if (!ids.add(r.feedbackId())) {
                    throw new ReleaseException.Corrupt(where, "feedback " + r.feedbackId() + " appears twice");
                }
                KnownRelease release = releases.get(r.releaseId());
                if (release == null) {
                    throw new ReleaseException.Corrupt(where, "release " + r.releaseId() + " is not in the manifest's releases");
                }
                used.add(r.releaseId());
                if (!release.spaceFingerprint().equals(r.spaceFingerprint())) {
                    throw new ReleaseException.Corrupt(where, "space " + r.spaceFingerprint()
                            + " is not the release's space " + release.spaceFingerprint());
                }
                if (r.rating() != null && !release.feedbackScale().contains(r.rating())) {
                    throw new ReleaseException.Corrupt(where, "rating " + r.rating() + " is outside the release's scale "
                            + release.feedbackScale().ratingMin() + ".." + release.feedbackScale().ratingMax());
                }
            }
        }
        if (n != manifest.records()) {
            throw new ReleaseException.Corrupt(PackagePaths.FEEDBACK, n + " records; the manifest counts " + manifest.records());
        }
        if (used.size() != releases.size()) {
            Set<UUID> unused = new HashSet<>(releases.keySet());
            unused.removeAll(used);
            throw new ReleaseException.Corrupt(PackagePaths.MANIFEST, "releases " + unused + " are named by no record");
        }
        return manifest;
    }
}
