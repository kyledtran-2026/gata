package net.peaxy.gata.core.release;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * An open release package. Opening checks the zip, the entry names, and that the manifest is a
 * release manifest of a format version this reader knows; {@link ManifestVerifier} checks the
 * signature and {@link ReleaseValidator} the rest, before anything is loaded.
 */
public final class ReleasePackage extends PackageReader {

    private final ReleaseManifest manifest;

    private ReleasePackage(Opened opened, ReleaseManifest manifest) {
        super(opened);
        this.manifest = manifest;
    }

    /**
     * Opens a package.
     *
     * @throws ReleaseException.Corrupt     not a zip, an unsafe or repeated entry name, no or an unreadable manifest
     * @throws ReleaseException.Unsupported another format, or a major version this reader does not know
     */
    public static ReleasePackage open(Path file) throws IOException {
        Opened opened = openZip(file, ReleaseFormat.RELEASE, "release");
        try {
            return new ReleasePackage(opened,
                    ReleaseJson.read(PackagePaths.MANIFEST, opened.manifestBytes(), ReleaseManifest.class));
        } catch (RuntimeException e) {
            opened.zip().close();
            throw e;
        }
    }

    public ReleaseManifest manifest() {
        return manifest;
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
}
