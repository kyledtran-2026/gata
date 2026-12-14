package net.peaxy.gata.core.release;

import net.peaxy.gata.core.release.ReleaseManifest.FileEntry;
import org.jspecify.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes a release package. Entries are streamed: each is hashed and counted while it is written,
 * so the writer holds one block of data at a time however large the release is. The manifest is
 * written last, from {@link #entries()}, because it lists every other entry's size and hash.
 *
 * <p>Typical use:
 * <pre>{@code
 * try (ReleaseWriter w = ReleaseWriter.create(file)) {
 *     w.writeJson(PackagePaths.PROJECT, project);
 *     long chunks = w.writeNdjson(PackagePaths.CHUNKS, chunkStream);
 *     w.writeVectors(PackagePaths.CONTENT_VECTORS, dimension, vectorIterator);
 *     ...
 *     w.finish(manifestBuiltFrom(w.entries()), signerOrNull);
 * }
 * }</pre>
 *
 * <p><b>Compression.</b> JSON entries are deflated. Vectors, images and source files gain nothing
 * from compression, so they are written at deflate level 0: their bytes pass through unchanged in
 * stored blocks. A zip {@code STORED} entry would need its CRC and size before its data, which a
 * streamed entry does not have without a second pass over a temporary file.
 *
 * <p><b>Reproducible.</b> Every entry carries the same fixed time, so the same content written in
 * the same order gives the same bytes.
 *
 * <p>Not thread-safe: one builder writes one package.
 */
public final class ReleaseWriter implements Closeable {

    /** The zip epoch; a fixed time keeps packages of equal content byte-identical. */
    private static final LocalDateTime ENTRY_TIME = LocalDateTime.of(1980, 1, 1, 0, 0);
    private static final int BUFFER = 64 * 1024;

    private final ZipOutputStream zip;
    private final Map<String, FileEntry> entries = new LinkedHashMap<>();
    private boolean manifestWritten;
    private boolean signatureWritten;

    public ReleaseWriter(OutputStream out) {
        this.zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
    }

    /** Creates the package file; refuses to overwrite one. */
    public static ReleaseWriter create(Path file) throws IOException {
        return new ReleaseWriter(new BufferedOutputStream(
                Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), BUFFER));
    }

    /** Writes one record as a JSON document, such as {@code data/project.json}. */
    public FileEntry writeJson(String path, Object record) throws IOException {
        byte[] json = ReleaseJson.writeBytes(record);
        return entry(path, out -> out.write(json));
    }

    /** Writes records as NDJSON, one per line; returns how many. */
    public long writeNdjson(String path, Stream<?> records) throws IOException {
        long[] count = {0};
        entry(path, out -> {
            Iterator<?> it = records.iterator();
            while (it.hasNext()) {
                out.write(ReleaseJson.writeBytes(it.next()));
                out.write('\n');
                count[0]++;
            }
        });
        return count[0];
    }

    /** Writes vectors of one dimension as float16; returns how many. */
    public long writeVectors(String path, int dimension, Iterator<float[]> vectors) throws IOException {
        long[] count = {0};
        entry(path, out -> {
            VectorCodec.Writer writer = new VectorCodec.Writer(out, dimension);
            while (vectors.hasNext()) {
                writer.write(vectors.next());
            }
            writer.flush();
            count[0] = writer.count();
        });
        return count[0];
    }

    /** Copies a file's bytes into the package; does not close {@code in}. */
    public FileEntry writeFile(String path, InputStream in) throws IOException {
        return entry(path, in::transferTo);
    }

    public FileEntry writeFile(String path, Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return writeFile(path, in);
        }
    }

    /** The entries written so far, in order: what the manifest's {@code files} must list. */
    public List<FileEntry> entries() {
        return List.copyOf(entries.values());
    }

    public boolean has(String path) {
        return entries.containsKey(path);
    }

    /**
     * Writes {@code manifest.json}. The manifest must list exactly the entries written, with their
     * sizes and hashes; nothing can be added afterwards except the signature.
     *
     * @return the manifest's bytes, which a signature signs
     */
    public byte[] writeManifest(ReleaseManifest manifest) throws IOException {
        if (manifestWritten) {
            throw new IllegalStateException("The manifest is already written");
        }
        Map<String, FileEntry> listed = new LinkedHashMap<>();
        manifest.files().forEach(f -> listed.put(f.path(), f));
        if (!listed.equals(entries)) {
            List<String> differ = new ArrayList<>();
            entries.forEach((p, e) -> {
                if (!e.equals(listed.get(p))) {
                    differ.add(p);
                }
            });
            listed.keySet().stream().filter(p -> !entries.containsKey(p)).forEach(differ::add);
            throw new IllegalArgumentException("The manifest's files do not match the entries written: " + differ);
        }
        byte[] json = ReleaseJson.writeBytes(manifest);
        putEntry(PackagePaths.MANIFEST, false);
        zip.write(json);
        zip.closeEntry();
        manifestWritten = true;
        return json;
    }

    /**
     * Writes the manifest and, when a signer is given, its signature: the last two entries of
     * every package.
     */
    public void finish(ReleaseManifest manifest, @Nullable ManifestSigner signer) throws IOException {
        byte[] bytes = writeManifest(manifest);
        if (signer != null) {
            writeSignature(signer.signatureEntry(bytes));
        }
    }

    /** Writes {@code manifest.sig}, the signature document over the manifest's bytes. */
    public void writeSignature(byte[] signatureJson) throws IOException {
        if (!manifestWritten || signatureWritten) {
            throw new IllegalStateException("The signature follows the manifest, once");
        }
        putEntry(PackagePaths.SIGNATURE, false);
        zip.write(signatureJson);
        zip.closeEntry();
        signatureWritten = true;
    }

    /**
     * Finishes the zip. A package closed without a manifest is incomplete, and no reader opens it;
     * the caller deletes the file.
     */
    @Override
    public void close() throws IOException {
        zip.close();
    }

    @FunctionalInterface
    private interface Body {
        void write(OutputStream out) throws IOException;
    }

    private FileEntry entry(String path, Body body) throws IOException {
        PackagePaths.requireSafe(path);
        if (path.equals(PackagePaths.MANIFEST) || path.equals(PackagePaths.SIGNATURE)) {
            throw new IllegalArgumentException(path + " is written by writeManifest and writeSignature");
        }
        if (manifestWritten) {
            throw new IllegalStateException("No entry can follow the manifest: " + path);
        }
        if (entries.containsKey(path)) {
            throw new IllegalArgumentException("Entry already written: " + path);
        }
        putEntry(path, PackagePaths.isStored(path));
        Counting counting = new Counting(zip);
        MessageDigest digest = sha256();
        try (OutputStream out = new DigestOutputStream(counting, digest)) {
            body.write(out);
        }
        zip.closeEntry();
        FileEntry entry = new FileEntry(path, counting.count, HexFormat.of().formatHex(digest.digest()));
        entries.put(path, entry);
        return entry;
    }

    private void putEntry(String path, boolean uncompressed) throws IOException {
        zip.setLevel(uncompressed ? Deflater.NO_COMPRESSION : Deflater.DEFAULT_COMPRESSION);
        ZipEntry e = new ZipEntry(path);
        e.setTimeLocal(ENTRY_TIME);
        zip.putNextEntry(e);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java runtime", e);
        }
    }

    /** Counts bytes into the zip; closing it closes the entry's view only, never the zip. */
    private static final class Counting extends FilterOutputStream {

        long count;

        Counting(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }

        @Override
        public void close() {
            // The zip stays open for the next entry.
        }
    }
}
