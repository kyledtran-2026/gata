package net.peaxy.gata.core.release;

import net.peaxy.gata.core.release.ReleaseManifest.FileEntry;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipException;

/**
 * Checks a package before anything is loaded from it: format version, channel, every entry's size
 * and hash against the manifest, and every record against the others (format section 8, steps 2
 * and 3). Signature and canaries are separate steps, because they need keys and an embedding
 * server.
 *
 * <p>Stops at the first problem with the exception that names it. A package that passes can be
 * loaded record by record without a loader checking a reference again: every chunk's document,
 * section and vector row, every question's chunk, every image's file, and every count hold.
 *
 * <p>Reads every entry once for the hashes and every record entry once more for the references,
 * holding the ids of documents, chunks and images (tens of bytes each) and nothing else.
 */
public final class ReleaseValidator {

    /** Tolerance on the length of a stored unit vector after float16 rounding. */
    static final double NORM_TOLERANCE = 1e-2;

    /** @param acceptedChannels the channels this install loads */
    public record Settings(Set<Channel> acceptedChannels) {

        public Settings {
            acceptedChannels = Set.copyOf(acceptedChannels);
            if (acceptedChannels.isEmpty()) {
                throw new IllegalArgumentException("An install accepts at least one channel");
            }
        }

        public static Settings acceptAll() {
            return new Settings(EnumSet.allOf(Channel.class));
        }
    }

    /** The entries every release has. */
    static final List<String> REQUIRED = List.of(PackagePaths.PROJECT, PackagePaths.DOCUMENTS, PackagePaths.SECTIONS,
            PackagePaths.CHUNKS, PackagePaths.QUESTIONS, PackagePaths.IMAGES, PackagePaths.CHUNK_IMAGES,
            PackagePaths.CONTENT_VECTORS, PackagePaths.QUESTION_VECTORS);

    private final ReleasePackage pkg;
    private final ReleaseManifest manifest;
    private final Map<String, FileEntry> files = new HashMap<>();

    // What later records refer to.
    private final Map<UUID, Integer> documentVersions = new HashMap<>();
    private final Map<UUID, Integer> sectionCounts = new HashMap<>();
    private final Map<UUID, Integer> chunkOrder = new HashMap<>();
    private final Set<UUID> imageIds = new HashSet<>();

    private ReleaseValidator(ReleasePackage pkg) {
        this.pkg = pkg;
        this.manifest = pkg.manifest();
        manifest.files().forEach(f -> files.put(f.path(), f));
    }

    /**
     * Validates the package.
     *
     * @return the manifest of the package, now known to describe it
     * @throws ReleaseException.Unsupported    a format version this reader does not know
     * @throws ReleaseException.ChannelRefused a channel the install does not accept
     * @throws ReleaseException.Corrupt        anything else that does not hold, naming the entry and line
     */
    public static ReleaseManifest validate(ReleasePackage pkg, Settings settings) throws IOException {
        ReleaseValidator v = new ReleaseValidator(pkg);
        v.checkVersionAndChannel(settings);
        v.checkEntries();
        v.checkRecords();
        return v.manifest;
    }

    private void checkVersionAndChannel(Settings settings) {
        if (!ReleaseFormat.VERSION.canRead(manifest.formatVersion())) {
            throw new ReleaseException.Unsupported("Release format " + manifest.formatVersion() + " is not readable");
        }
        if (!settings.acceptedChannels().contains(manifest.channel())) {
            throw new ReleaseException.ChannelRefused(manifest.channel(), settings.acceptedChannels());
        }
    }

    // ---------------------------------------------------------------- entries

    private void checkEntries() throws IOException {
        Set<String> present = new TreeSet<>(pkg.entryNames());
        present.remove(PackagePaths.MANIFEST);
        present.remove(PackagePaths.SIGNATURE);
        for (String p : present) {
            if (!files.containsKey(p)) {
                throw new ReleaseException.Corrupt(p, "is in the package but not listed in the manifest");
            }
        }
        for (FileEntry f : manifest.files()) {
            if (!pkg.has(f.path())) {
                throw new ReleaseException.Corrupt(f.path(), "is listed in the manifest but missing from the package");
            }
        }
        for (String p : REQUIRED) {
            if (!files.containsKey(p)) {
                throw new ReleaseException.Corrupt(p, "every release has this entry");
            }
        }
        if ((manifest.evaluation() != null) != files.containsKey(PackagePaths.EVALUATION)) {
            throw new ReleaseException.Corrupt(PackagePaths.EVALUATION, manifest.evaluation() != null
                    ? "missing, but the manifest has an evaluation"
                    : "present, but the manifest has no evaluation");
        }
        for (FileEntry f : manifest.files()) {
            checkHash(f);
        }
    }

    private void checkHash(FileEntry f) throws IOException {
        MessageDigest digest = sha256();
        long size = 0;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = pkg.open(f.path())) {
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                digest.update(buffer, 0, n);
                size += n;
            }
        } catch (ZipException e) {
            throw new ReleaseException.Corrupt(f.path(), "cannot be read from the zip: " + e.getMessage(), e);
        }
        if (size != f.size()) {
            throw new ReleaseException.Corrupt(f.path(), size + " bytes; the manifest lists " + f.size());
        }
        String sha = HexFormat.of().formatHex(digest.digest());
        if (!sha.equals(f.sha256())) {
            throw new ReleaseException.Corrupt(f.path(), "SHA-256 is " + sha + "; the manifest lists " + f.sha256());
        }
    }

    // ---------------------------------------------------------------- records

    private void checkRecords() throws IOException {
        ProjectRecord project = pkg.project();
        if (!project.id().equals(manifest.project().id()) || !project.objectName().equals(manifest.project().objectName())) {
            throw new ReleaseException.Corrupt(PackagePaths.PROJECT, "is not the manifest's project " + manifest.project().id());
        }
        ReleaseManifest.Counts counts = manifest.counts();
        count(PackagePaths.DOCUMENTS, checkDocuments(), counts.documents());
        count(PackagePaths.SECTIONS, checkSections(), counts.sections());
        count(PackagePaths.CHUNKS, checkChunks(), counts.chunks());
        count(PackagePaths.QUESTIONS, checkQuestions(project.questionsPerChunk()), counts.questions());
        count(PackagePaths.IMAGES, checkImages(), counts.images());
        count(PackagePaths.CHUNK_IMAGES, checkChunkImages(), counts.chunkImages());
        if (manifest.evaluation() != null) {
            count(PackagePaths.EVALUATION, checkEvaluation(), manifest.evaluation().questions());
        }
        checkVectors(PackagePaths.CONTENT_VECTORS, counts.chunks());
        checkVectors(PackagePaths.QUESTION_VECTORS, counts.questions());
    }

    private long checkDocuments() throws IOException {
        Set<UUID> excluded = new HashSet<>();
        manifest.excluded().forEach(e -> excluded.add(e.documentId()));
        Map<UUID, UUID> parents = new HashMap<>();
        long n = 0;
        try (Stream<DocumentRecord> docs = pkg.documents()) {
            for (Iterator<DocumentRecord> it = docs.iterator(); it.hasNext(); ) {
                DocumentRecord d = it.next();
                String where = PackagePaths.DOCUMENTS + ":" + ++n;
                if (documentVersions.put(d.id(), d.version()) != null) {
                    throw new ReleaseException.Corrupt(where, "document " + d.id() + " appears twice");
                }
                if (excluded.contains(d.id())) {
                    throw new ReleaseException.Corrupt(where, "document " + d.id() + " is also listed as excluded");
                }
                listed(where, d.sourceFile(), "sourceFile");
                listed(where, d.pageFile(), "pageFile");
                if (d.parentDocumentId() != null) {
                    parents.put(d.id(), d.parentDocumentId());
                }
            }
        }
        // An attachment's parent is either released or named as excluded, so a reader can say which.
        parents.forEach((child, parent) -> {
            if (!documentVersions.containsKey(parent) && !excluded.contains(parent)) {
                throw new ReleaseException.Corrupt(PackagePaths.DOCUMENTS, "document " + child + " names parent "
                        + parent + ", which is neither released nor excluded");
            }
        });
        return n;
    }

    /** Sections come grouped by document, numbered 0.. without gaps, so every parent precedes its child. */
    private long checkSections() throws IOException {
        Grouping<UUID> groups = new Grouping<>(PackagePaths.SECTIONS, "document");
        long n = 0;
        try (Stream<SectionRecord> sections = pkg.sections()) {
            for (Iterator<SectionRecord> it = sections.iterator(); it.hasNext(); ) {
                SectionRecord s = it.next();
                String where = PackagePaths.SECTIONS + ":" + ++n;
                knownDocument(where, s.documentId());
                groups.enter(where, s.documentId());
                int next = sectionCounts.getOrDefault(s.documentId(), 0);
                if (s.sectionNo() != next) {
                    throw new ReleaseException.Corrupt(where, "section " + s.sectionNo() + " of document "
                            + s.documentId() + "; expected section " + next);
                }
                sectionCounts.put(s.documentId(), next + 1);
            }
        }
        return n;
    }

    /** Chunks come grouped by document with ordinals 1.. without gaps: a hit's neighbours are ordinal ± 1. */
    private long checkChunks() throws IOException {
        Grouping<UUID> groups = new Grouping<>(PackagePaths.CHUNKS, "document");
        Map<UUID, Integer> lastOrdinal = new HashMap<>();
        long n = 0;
        try (Stream<ChunkRecord> chunks = pkg.chunks()) {
            for (Iterator<ChunkRecord> it = chunks.iterator(); it.hasNext(); ) {
                ChunkRecord c = it.next();
                String where = PackagePaths.CHUNKS + ":" + (n + 1);
                int version = knownDocument(where, c.documentId());
                if (c.documentVersion() != version) {
                    throw new ReleaseException.Corrupt(where, "chunk of document version " + c.documentVersion()
                            + "; the release has version " + version);
                }
                groups.enter(where, c.documentId());
                int expected = lastOrdinal.getOrDefault(c.documentId(), 0) + 1;
                if (c.ordinal() != expected) {
                    throw new ReleaseException.Corrupt(where, "ordinal " + c.ordinal() + "; expected " + expected);
                }
                lastOrdinal.put(c.documentId(), c.ordinal());
                if (c.sectionNo() >= sectionCounts.getOrDefault(c.documentId(), 0)) {
                    throw new ReleaseException.Corrupt(where, "section " + c.sectionNo() + " is not in sections.ndjson");
                }
                if (!c.hashMatches()) {
                    throw new ReleaseException.Corrupt(where, "embedSha256 is not the hash of the chunk's header and text");
                }
                if (chunkOrder.put(c.id(), (int) n) != null) {
                    throw new ReleaseException.Corrupt(where, "chunk " + c.id() + " appears twice");
                }
                n++;
            }
        }
        return n;
    }

    /** Questions follow their chunks' order, numbered 1.. per chunk, at most questionsPerChunk. */
    private long checkQuestions(int questionsPerChunk) throws IOException {
        int lastChunk = -1;
        int lastNo = 0;
        long n = 0;
        try (Stream<QuestionRecord> questions = pkg.questions()) {
            for (Iterator<QuestionRecord> it = questions.iterator(); it.hasNext(); ) {
                QuestionRecord q = it.next();
                String where = PackagePaths.QUESTIONS + ":" + ++n;
                int chunk = knownChunk(where, q.chunkId());
                if (chunk < lastChunk) {
                    throw new ReleaseException.Corrupt(where, "questions are not in the order of chunks.ndjson");
                }
                if (chunk != lastChunk) {
                    lastChunk = chunk;
                    lastNo = 0;
                }
                if (q.questionNo() != lastNo + 1) {
                    throw new ReleaseException.Corrupt(where, "question " + q.questionNo() + " of its chunk; expected "
                            + (lastNo + 1));
                }
                lastNo = q.questionNo();
                if (q.questionNo() > questionsPerChunk) {
                    throw new ReleaseException.Corrupt(where, "question " + q.questionNo()
                            + " exceeds the project's questionsPerChunk " + questionsPerChunk);
                }
                if (!q.hashMatches()) {
                    throw new ReleaseException.Corrupt(where, "questionSha256 is not the hash of the question");
                }
            }
        }
        return n;
    }

    private long checkImages() throws IOException {
        long n = 0;
        try (Stream<ImageRecord> images = pkg.images()) {
            for (Iterator<ImageRecord> it = images.iterator(); it.hasNext(); ) {
                ImageRecord i = it.next();
                String where = PackagePaths.IMAGES + ":" + ++n;
                knownDocument(where, i.documentId());
                if (!imageIds.add(i.id())) {
                    throw new ReleaseException.Corrupt(where, "image " + i.id() + " appears twice");
                }
                FileEntry file = java.util.Objects.requireNonNull(listed(where, i.file(), "file"));
                if (!file.sha256().equals(i.sha256())) {
                    throw new ReleaseException.Corrupt(where, "sha256 differs from that of " + i.file());
                }
            }
        }
        return n;
    }

    /** Grouped by chunk in chunk order, positions 1.. per chunk. */
    private long checkChunkImages() throws IOException {
        int lastChunk = -1;
        int lastPosition = 0;
        Set<UUID> imagesOfChunk = new HashSet<>();
        long n = 0;
        try (Stream<ChunkImageRecord> links = pkg.chunkImages()) {
            for (Iterator<ChunkImageRecord> it = links.iterator(); it.hasNext(); ) {
                ChunkImageRecord l = it.next();
                String where = PackagePaths.CHUNK_IMAGES + ":" + ++n;
                int chunk = knownChunk(where, l.chunkId());
                if (!imageIds.contains(l.imageId())) {
                    throw new ReleaseException.Corrupt(where, "image " + l.imageId() + " is not in images.ndjson");
                }
                if (chunk < lastChunk) {
                    throw new ReleaseException.Corrupt(where, "links are not in the order of chunks.ndjson");
                }
                if (chunk != lastChunk) {
                    lastChunk = chunk;
                    lastPosition = 0;
                    imagesOfChunk.clear();
                }
                if (l.position() != lastPosition + 1) {
                    throw new ReleaseException.Corrupt(where, "position " + l.position() + "; expected " + (lastPosition + 1));
                }
                lastPosition = l.position();
                if (!imagesOfChunk.add(l.imageId())) {
                    throw new ReleaseException.Corrupt(where, "image " + l.imageId() + " is linked to its chunk twice");
                }
            }
        }
        return n;
    }

    private long checkEvaluation() throws IOException {
        Set<String> ids = new HashSet<>();
        long n = 0;
        try (Stream<EvaluationRecord> questions = pkg.evaluation()) {
            for (Iterator<EvaluationRecord> it = questions.iterator(); it.hasNext(); ) {
                EvaluationRecord q = it.next();
                String where = PackagePaths.EVALUATION + ":" + ++n;
                if (!ids.add(q.id())) {
                    throw new ReleaseException.Corrupt(where, "question id " + q.id() + " appears twice");
                }
            }
        }
        return n;
    }

    /**
     * The file holds exactly one vector per record, each finite and, in a normalized space, of unit
     * length: a vector of another model or a scrambled row is caught here, not by a bad ranking.
     */
    private void checkVectors(String path, long expected) throws IOException {
        SpaceInfo space = manifest.embeddingSpace();
        long size = files.get(path).size();
        long expectedSize = space.vectorEncoding().fileSize(expected, space.dimension());
        if (size != expectedSize) {
            throw new ReleaseException.Corrupt(path, size + " bytes; " + expected + " vectors of " + space.dimension()
                    + " values take " + expectedSize);
        }
        boolean normalized = space.spec().normalized();
        long row = 0;
        try (Stream<float[]> vectors = pkg.vectors(path)) {
            for (Iterator<float[]> it = vectors.iterator(); it.hasNext(); row++) {
                float[] v;
                try {
                    v = it.next();
                } catch (IllegalArgumentException e) {
                    throw new ReleaseException.Corrupt(path, e.getMessage(), e);
                }
                if (normalized && Math.abs(VectorCodec.norm(v) - 1) > NORM_TOLERANCE) {
                    throw new ReleaseException.Corrupt(path, "vector " + row + " has length " + VectorCodec.norm(v)
                            + " in a normalized space");
                }
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void count(String path, long actual, long listed) {
        if (actual != listed) {
            throw new ReleaseException.Corrupt(path, actual + " records; the manifest counts " + listed);
        }
    }

    private int knownDocument(String where, UUID documentId) {
        Integer version = documentVersions.get(documentId);
        if (version == null) {
            throw new ReleaseException.Corrupt(where, "document " + documentId + " is not in documents.ndjson");
        }
        return version;
    }

    private int knownChunk(String where, UUID chunkId) {
        Integer order = chunkOrder.get(chunkId);
        if (order == null) {
            throw new ReleaseException.Corrupt(where, "chunk " + chunkId + " is not in chunks.ndjson");
        }
        return order;
    }

    private @Nullable FileEntry listed(String where, @Nullable String path, String field) {
        if (path == null) {
            return null;
        }
        FileEntry f = files.get(path);
        if (f == null) {
            throw new ReleaseException.Corrupt(where, field + " " + path + " is not an entry of the package");
        }
        return f;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java runtime", e);
        }
    }

    /** Checks that records of one key come together: once a key's run ends, it does not come back. */
    private static final class Grouping<K> {

        private final String path;
        private final String what;
        private final Set<K> done = new HashSet<>();
        private @Nullable K current;

        Grouping(String path, String what) {
            this.path = path;
            this.what = what;
        }

        void enter(String where, K key) {
            if (key.equals(current)) {
                return;
            }
            if (current != null) {
                done.add(current);
            }
            if (done.contains(key)) {
                throw new ReleaseException.Corrupt(where, "records of " + what + " " + key + " are not together in " + path);
            }
            current = key;
        }
    }
}
