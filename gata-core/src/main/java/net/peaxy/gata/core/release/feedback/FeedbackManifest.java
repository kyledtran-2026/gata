package net.peaxy.gata.core.release.feedback;

import net.peaxy.gata.core.release.FormatVersion;
import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.ReleaseFormat;
import net.peaxy.gata.core.release.ReleaseManifest.FileEntry;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * {@code manifest.json} of a feedback bundle. A bundle holds the feedback of one project, about
 * one or more of its releases; GATA-IN resolves the project from the releases and refuses a
 * bundle whose releases are not that project's.
 *
 * @param releases every release a record names, each once
 * @param records  lines of {@code feedback.ndjson}
 * @param files    every entry except the manifest and its signature
 */
public record FeedbackManifest(String format, FormatVersion formatVersion, UUID bundleId, UUID projectId,
                               Instant createdAt, Producer producer, List<UUID> releases, int records,
                               List<FileEntry> files) {

    public FeedbackManifest {
        if (!ReleaseFormat.FEEDBACK.equals(format)) {
            throw new IllegalArgumentException("Not a feedback manifest: format is " + format);
        }
        Objects.requireNonNull(formatVersion, "formatVersion is required");
        Objects.requireNonNull(bundleId, "bundleId is required");
        Objects.requireNonNull(projectId, "projectId is required");
        Objects.requireNonNull(createdAt, "createdAt is required");
        Objects.requireNonNull(producer, "producer is required");
        releases = releases == null ? List.of() : List.copyOf(releases);
        if (releases.isEmpty() || new HashSet<>(releases).size() != releases.size()) {
            throw new IllegalArgumentException("releases must name at least one release, each once");
        }
        if (records < 0) {
            throw new IllegalArgumentException("records must not be negative");
        }
        files = files == null ? List.of() : List.copyOf(files);
        Set<String> paths = new HashSet<>();
        for (FileEntry f : files) {
            if (!paths.add(f.path()) || f.path().equals(PackagePaths.MANIFEST) || f.path().equals(PackagePaths.SIGNATURE)) {
                throw new IllegalArgumentException("Entry listed twice, or the manifest listed: " + f.path());
            }
        }
    }

    /** {@code feedback.<bundle id>.gata.zip} */
    public String fileName() {
        return "feedback." + bundleId + ReleaseFormat.FILE_SUFFIX;
    }

    /**
     * @param installId GATA-CHAT's id of the install that wrote the bundle, so GATA-IN can tell
     *                  sites apart without knowing their users
     */
    public record Producer(String application, String build, String installId) {
        public Producer {
            for (String v : new String[]{application, build, installId}) {
                if (v == null || v.isBlank()) {
                    throw new IllegalArgumentException("application, build and installId are required");
                }
            }
        }
    }
}
