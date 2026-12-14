package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * An open release package. Opening checks what can be checked cheaply: that the file is a zip,
 * that every entry name is safe, and that the manifest is a release manifest of a format version
 * this reader knows. {@link ReleaseValidator} checks the rest before anything is loaded.
 *
 * <p>Records are read as streams, line by line, so a reader holds one record at a time. Each
 * stream holds an open entry and must be closed (try-with-resources). A record that cannot be
 * read becomes {@link ReleaseException.Corrupt} naming the entry and line.
 */
public final class ReleasePackage implements Closeable {

    /** A manifest larger than this is not one GATA wrote; reading it whole would only waste memory. */
    static final int MAX_MANIFEST_BYTES = 64 * 1024 * 1024;
    static final int MAX_SIGNATURE_BYTES = 64 * 1024;

    private final Path file;
    private final ZipFile zip;
    private final Map<String, ZipEntry> entries;
    private final byte[] manifestBytes;
    private final byte @Nullable [] signature;
    private final ReleaseManifest manifest;

    /** What every manifest has, read before the rest so a newer major version is reported as such. */
    record Header(String format, String formatVersion) {
    }

    private ReleasePackage(Path file, ZipFile zip, Map<String, ZipEntry> entries, byte[] manifestBytes,
                           byte @Nullable [] signature, ReleaseManifest manifest) {
        this.file = file;
        this.zip = zip;
        this.entries = entries;
        this.manifestBytes = manifestBytes;
        this.signature = signature;
        this.manifest = manifest;
    }

    /**
     * Opens a package.
     *
     * @throws ReleaseException.Corrupt     not a zip, an unsafe or repeated entry name, no or an unreadable manifest
     * @throws ReleaseException.Unsupported another format, or a major version this reader does not know
     */
    public static ReleasePackage open(Path file) throws IOException {
        ZipFile zip;
        try {
            zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8);
        } catch (ZipException e) {
            throw new ReleaseException.Corrupt(null, file.getFileName() + " is not a zip file", e);
        }
        try {
            Map<String, ZipEntry> entries = entries(zip);
            byte[] manifestBytes = read(zip, entries, PackagePaths.MANIFEST, MAX_MANIFEST_BYTES);
            if (manifestBytes == null) {
                throw new ReleaseException.Corrupt(PackagePaths.MANIFEST, "missing; this is not a release package");
            }
            byte[] signature = read(zip, entries, PackagePaths.SIGNATURE, MAX_SIGNATURE_BYTES);
            Header header = ReleaseJson.read(PackagePaths.MANIFEST, manifestBytes, Header.class);
            if (!ReleaseFormat.RELEASE.equals(header.format())) {
                throw new ReleaseException.Unsupported("Not a GATA release: format is " + header.format());
            }
            FormatVersion version;
            try {
                version = FormatVersion.parse(header.formatVersion());
            } catch (IllegalArgumentException e) {
                throw new ReleaseException.Corrupt(PackagePaths.MANIFEST, e.getMessage(), e);
            }
            if (!ReleaseFormat.VERSION.canRead(version)) {
                throw new ReleaseException.Unsupported("Release format " + version + " cannot be read by format "
                        + ReleaseFormat.VERSION + " readers; a reader of major version " + version.major() + " is needed");
            }
            ReleaseManifest manifest = ReleaseJson.read(PackagePaths.MANIFEST, manifestBytes, ReleaseManifest.class);
            return new ReleasePackage(file, zip, entries, manifestBytes, signature, manifest);
        } catch (IOException | RuntimeException e) {
            zip.close();
            throw e;
        }
    }

    public Path file() {
        return file;
    }

    public ReleaseManifest manifest() {
        return manifest;
    }

    /** The manifest exactly as stored: what the signature signs. */
    public byte[] manifestBytes() {
        return manifestBytes.clone();
    }

    /** The signature document, when the package is signed. */
    public Optional<byte[]> signature() {
        return Optional.ofNullable(signature).map(byte[]::clone);
    }

    /** Every entry name, manifest and signature included, in zip order. */
    public Set<String> entryNames() {
        return Collections.unmodifiableSet(entries.keySet());
    }

    public boolean has(String path) {
        return entries.containsKey(path);
    }

    /** Uncompressed size of an entry as the zip records it. */
    public long size(String path) {
        return entry(path).getSize();
    }

    /** The entry's bytes; the caller closes the stream. */
    public InputStream open(String path) throws IOException {
        return zip.getInputStream(entry(path));
    }

    public ProjectRecord project() throws IOException {
        try (InputStream in = open(PackagePaths.PROJECT)) {
            return ReleaseJson.read(PackagePaths.PROJECT, in.readAllBytes(), ProjectRecord.class);
        }
    }

    public Stream<DocumentRecord> documents() throws IOException {
        return records(PackagePaths.DOCUMENTS, DocumentRecord.class);
    }

    public Stream<SectionRecord> sections() throws IOException {
        return records(PackagePaths.SECTIONS, SectionRecord.class);
    }

    public Stream<ChunkRecord> chunks() throws IOException {
        return records(PackagePaths.CHUNKS, ChunkRecord.class);
    }

    public Stream<QuestionRecord> questions() throws IOException {
        return records(PackagePaths.QUESTIONS, QuestionRecord.class);
    }

    public Stream<ImageRecord> images() throws IOException {
        return records(PackagePaths.IMAGES, ImageRecord.class);
    }

    public Stream<ChunkImageRecord> chunkImages() throws IOException {
        return records(PackagePaths.CHUNK_IMAGES, ChunkImageRecord.class);
    }

    /** The evaluation set; empty when the release has none. */
    public Stream<EvaluationRecord> evaluation() throws IOException {
        return has(PackagePaths.EVALUATION) ? records(PackagePaths.EVALUATION, EvaluationRecord.class) : Stream.empty();
    }

    /**
     * The records of an NDJSON entry, in order. Lines must be valid UTF-8 and not blank; a bad line
     * is {@link ReleaseException.Corrupt} naming {@code path:line}.
     */
    public <T> Stream<T> records(String path, Class<T> type) throws IOException {
        InputStream in = open(path);
        // Malformed UTF-8 is an error, not replacement characters that would change a hashed text.
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)));
        Spliterator<T> lines = new Spliterators.AbstractSpliterator<>(Long.MAX_VALUE,
                Spliterator.ORDERED | Spliterator.NONNULL) {
            private long lineNo;

            @Override
            public boolean tryAdvance(Consumer<? super T> action) {
                String line;
                try {
                    line = reader.readLine();
                } catch (CharacterCodingException e) {
                    throw new ReleaseException.Corrupt(path + ":" + (lineNo + 1), "not valid UTF-8", e);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                if (line == null) {
                    return false;
                }
                lineNo++;
                String where = path + ":" + lineNo;
                if (line.isBlank()) {
                    throw new ReleaseException.Corrupt(where, "blank line");
                }
                action.accept(ReleaseJson.read(where, line, type));
                return true;
            }
        };
        return StreamSupport.stream(lines, false).onClose(() -> {
            try {
                reader.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** The vectors of a vector entry, in order, with the manifest's dimension. Close the stream. */
    public Stream<float[]> vectors(String path) throws IOException {
        InputStream in = open(path);
        VectorCodec.Reader reader = new VectorCodec.Reader(in, manifest.embeddingSpace().dimension());
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(reader, Spliterator.ORDERED | Spliterator.NONNULL),
                false).onClose(() -> {
            try {
                in.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /**
     * Copies an entry to {@code dir}/{@code path}, creating folders, and returns the file. Entry
     * names were checked when the package was opened; the target is checked again here, so a
     * name can never place a file outside {@code dir}.
     */
    public Path extract(String path, Path dir) throws IOException {
        Path root = dir.toAbsolutePath().normalize();
        Path target = root.resolve(path).normalize();
        if (!target.startsWith(root)) {
            throw new ReleaseException.Corrupt(path, "would be written outside " + root);
        }
        Files.createDirectories(target.getParent());
        try (InputStream in = open(path)) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }

    private ZipEntry entry(String path) {
        ZipEntry e = entries.get(path);
        if (e == null) {
            throw new ReleaseException.Corrupt(path, "no such entry in the package");
        }
        return e;
    }

    private static Map<String, ZipEntry> entries(ZipFile zip) {
        Map<String, ZipEntry> entries = new LinkedHashMap<>();
        Enumeration<? extends ZipEntry> all = zip.entries();
        while (all.hasMoreElements()) {
            ZipEntry e = all.nextElement();
            if (e.isDirectory()) {
                continue;  // Some zip tools add folder entries; they hold nothing.
            }
            try {
                PackagePaths.requireSafe(e.getName());
            } catch (IllegalArgumentException ex) {
                throw new ReleaseException.Corrupt(null, ex.getMessage(), ex);
            }
            if (entries.put(e.getName(), e) != null) {
                throw new ReleaseException.Corrupt(e.getName(), "appears twice in the package");
            }
        }
        return entries;
    }

    private static byte @Nullable [] read(ZipFile zip, Map<String, ZipEntry> entries, String path, int max)
            throws IOException {
        ZipEntry e = entries.get(path);
        if (e == null) {
            return null;
        }
        try (InputStream in = zip.getInputStream(e)) {
            byte[] bytes = in.readNBytes(max + 1);
            if (bytes.length > max) {
                throw new ReleaseException.Corrupt(path, "larger than " + max + " bytes");
            }
            return bytes;
        }
    }
}
