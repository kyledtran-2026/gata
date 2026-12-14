package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * {@code manifest.json}: what a release is, and the size and hash of every other entry. The
 * signature covers this file's bytes, so through {@link #files()} it covers the whole package.
 *
 * <p>The constructor checks what the manifest can prove about itself: that its name, sequence and
 * owners agree, that {@code complete} matches the exclusions, that the channel allows an incomplete
 * release, and that no entry is listed twice. Whether the format version is supported is the
 * reader's decision, so a package of a newer major version is reported as unsupported, not corrupt.
 *
 * @param complete   true when no ACTIVE document of the project was left out
 * @param excluded   the documents left out, with the reason; empty when complete
 * @param evaluation absent when the release has no evaluation set
 * @param files      every entry except the manifest and its signature
 */
public record ReleaseManifest(String format, FormatVersion formatVersion, UUID releaseId, ReleaseName name,
                              int sequence, Channel channel, boolean complete, Instant createdAt,
                              Producer producer, Owner customer, Owner project, SpaceInfo embeddingSpace,
                              Counts counts, List<Excluded> excluded, @Nullable Evaluation evaluation,
                              FeedbackScale feedback, List<FileEntry> files) {

    public ReleaseManifest {
        if (!ReleaseFormat.RELEASE.equals(format)) {
            throw new IllegalArgumentException("Not a release manifest: format is " + format);
        }
        Require.nonNull(formatVersion, "formatVersion");
        Require.nonNull(releaseId, "releaseId");
        Require.nonNull(name, "name");
        if (name.sequence() != sequence) {
            throw new IllegalArgumentException("Name " + name + " does not match sequence " + sequence);
        }
        Require.nonNull(channel, "channel");
        Require.nonNull(createdAt, "createdAt");
        Require.nonNull(producer, "producer");
        Require.nonNull(customer, "customer");
        Require.nonNull(project, "project");
        if (!name.customer().equals(customer.objectName()) || !name.project().equals(project.objectName())) {
            throw new IllegalArgumentException("Name " + name + " does not match customer " + customer.objectName()
                    + " and project " + project.objectName());
        }
        Require.nonNull(embeddingSpace, "embeddingSpace");
        Require.nonNull(counts, "counts");
        excluded = Require.list(excluded);
        if (complete != excluded.isEmpty()) {
            throw new IllegalArgumentException(complete
                    ? "A complete release lists excluded documents"
                    : "An incomplete release names no excluded documents");
        }
        if (!complete && !channel.allowsIncomplete()) {
            throw new IllegalArgumentException("A " + channel + " release must be complete; "
                    + excluded.size() + " documents are excluded");
        }
        Require.nonNull(feedback, "feedback");
        files = Require.list(files);
        Set<String> paths = new HashSet<>();
        for (FileEntry f : files) {
            if (f.path().equals(PackagePaths.MANIFEST) || f.path().equals(PackagePaths.SIGNATURE)) {
                throw new IllegalArgumentException(f.path() + " is not listed in the manifest's files");
            }
            if (!paths.add(f.path())) {
                throw new IllegalArgumentException("Entry listed twice: " + f.path());
            }
        }
    }

    public Optional<FileEntry> file(String path) {
        return files.stream().filter(f -> f.path().equals(path)).findFirst();
    }

    /** @param build GATA build version, as GET /api/v1/version reports it */
    public record Producer(String application, String build) {
        public Producer {
            Require.text(application, "application");
            Require.text(build, "build");
        }
    }

    /** The customer or project, with the object name the release name is built from. */
    public record Owner(UUID id, String name, String objectName) {
        public Owner {
            Require.nonNull(id, "id");
            Require.text(name, "name");
            Require.objectName(objectName, "objectName");
        }
    }

    /** Records per entity; a reader checks each against the lines and vector files. */
    public record Counts(int documents, int sections, int chunks, int questions, int images, int chunkImages) {
        public Counts {
            Require.nonNegative(documents, "documents");
            Require.nonNegative(sections, "sections");
            Require.nonNegative(chunks, "chunks");
            Require.nonNegative(questions, "questions");
            Require.nonNegative(images, "images");
            Require.nonNegative(chunkImages, "chunkImages");
        }
    }

    public record Excluded(UUID documentId, String title, ExclusionReason reason) {
        public Excluded {
            Require.nonNull(documentId, "documentId");
            Require.text(title, "title");
            Require.nonNull(reason, "reason");
        }
    }

    /** The range GATA-CHAT's ratings use, so GATA-IN reads feedback without assuming a scale. */
    public record FeedbackScale(int ratingMin, int ratingMax) {

        public static final FeedbackScale DEFAULT = new FeedbackScale(1, 5);

        public FeedbackScale {
            if (ratingMin >= ratingMax) {
                throw new IllegalArgumentException("ratingMin " + ratingMin + " must be below ratingMax " + ratingMax);
            }
        }

        public boolean contains(int rating) {
            return rating >= ratingMin && rating <= ratingMax;
        }
    }

    /** An entry of the package: its uncompressed size and SHA-256. */
    public record FileEntry(String path, long size, String sha256) {
        public FileEntry {
            PackagePaths.requireSafe(path);
            if (size < 0) {
                throw new IllegalArgumentException("Size of " + path + " is negative");
            }
            Require.sha256(sha256, "sha256 of " + path);
        }
    }
}
