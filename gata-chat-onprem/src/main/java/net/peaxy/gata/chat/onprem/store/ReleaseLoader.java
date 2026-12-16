package net.peaxy.gata.chat.onprem.store;

import net.peaxy.gata.core.release.ChunkImageRecord;
import net.peaxy.gata.core.release.ChunkRecord;
import net.peaxy.gata.core.release.DocumentRecord;
import net.peaxy.gata.core.release.ImageRecord;
import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.QuestionRecord;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.release.SectionRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.Stream;

/**
 * Creates and fills the schema of one release, on one connection and in the caller's transaction:
 * a crash or an error at any point leaves no schema behind and needs no cleanup.
 */
final class ReleaseLoader {

    private static final Logger LOG = LoggerFactory.getLogger(ReleaseLoader.class);

    private final Connection connection;
    private final ReleasePackage pkg;
    private final SchemaName schema;

    ReleaseLoader(Connection connection, ReleasePackage pkg, SchemaName schema) {
        this.connection = connection;
        this.pkg = pkg;
        this.schema = schema;
    }

    void load() throws SQLException, IOException {
        ReleaseManifest manifest = pkg.manifest();
        ReleaseManifest.Counts counts = manifest.counts();
        long start = System.nanoTime();
        execute(ReleaseLayout.tables(schema, manifest.embeddingSpace().dimension()));
        documents(counts.documents());
        sections(counts.sections());
        chunks(counts.chunks());
        questions(counts.questions());
        images(counts.images());
        chunkImages(counts.chunkImages());
        long filled = System.nanoTime();
        execute(ReleaseLayout.indexes(schema));
        LOG.info("Loaded release {} into {}: {} chunks and {} questions written in {} ms, indexed in {} ms",
                manifest.name(), schema, counts.chunks(), counts.questions(),
                (filled - start) / 1_000_000, (System.nanoTime() - filled) / 1_000_000);
    }

    private void documents(int expected) throws SQLException, IOException {
        try (Stream<DocumentRecord> records = pkg.documents()) {
            copy(PackagePaths.DOCUMENTS, "documents", expected, List.of("id", "version", "version_id", "run_id", "title",
                    "source_url", "source_path", "parent_document_id", "version_token", "source_modified_at",
                    "content_type", "original_filename", "page_count", "required", "source_file", "page_file"),
                    records, (out, d) -> out.uuid(d.id()).integer(d.version()).uuid(d.versionId()).uuid(d.runId())
                            .text(d.title()).text(d.sourceUrl()).text(d.sourcePath()).uuid(d.parentDocumentId())
                            .text(d.versionToken()).instant(d.sourceModifiedAt()).text(d.contentType())
                            .text(d.originalFilename()).integer(d.pageCount()).bool(d.required())
                            .text(d.sourceFile()).text(d.pageFile()));
        }
    }

    private void sections(int expected) throws SQLException, IOException {
        try (Stream<SectionRecord> records = pkg.sections()) {
            copy(PackagePaths.SECTIONS, "sections", expected, List.of("document_id", "section_no", "parent_no", "kind",
                    "number", "title", "heading", "section_path", "depth", "first_ordinal", "last_ordinal",
                    "subtree_first_ordinal", "subtree_last_ordinal", "first_page_idx", "last_page_idx"),
                    records, (out, s) -> out.uuid(s.documentId()).integer(s.sectionNo()).integer(s.parentNo())
                            .text(s.kind()).text(s.number()).text(s.title()).text(s.heading()).text(s.sectionPath())
                            .integer(s.depth()).integer(s.firstOrdinal()).integer(s.lastOrdinal())
                            .integer(s.subtreeFirstOrdinal()).integer(s.subtreeLastOrdinal())
                            .integer(s.firstPageIdx()).integer(s.lastPageIdx()));
        }
    }

    private void chunks(int expected) throws SQLException, IOException {
        try (Stream<ChunkRecord> records = pkg.chunks()) {
            copy(PackagePaths.CHUNKS, "chunks", expected, List.of("id", "document_id", "document_version", "ordinal",
                    "kind", "section_no", "section_path", "header", "text", "token_count", "first_page_idx",
                    "last_page_idx", "page_labels", "embed_sha256"),
                    records, (out, c) -> out.uuid(c.id()).uuid(c.documentId()).integer(c.documentVersion())
                            .integer(c.ordinal()).text(c.kind().name()).integer(c.sectionNo()).text(c.sectionPath())
                            .text(c.header()).text(c.text()).integer(c.tokenCount()).integer(c.firstPageIdx())
                            .integer(c.lastPageIdx()).texts(c.pageLabels()).text(c.embedSha256()));
        }
        // A second pass over the records: vectors have their own table, and a connection runs one COPY at a time.
        try (Stream<ChunkRecord> records = pkg.chunks();
             Stream<float[]> vectors = pkg.vectors(PackagePaths.CONTENT_VECTORS)) {
            Iterator<float[]> vector = vectors.iterator();
            copy(PackagePaths.CONTENT_VECTORS, "chunk_vectors", expected, List.of("chunk_id", "embedding"),
                    records, (out, c) -> out.uuid(c.id()).halfvec(next(vector, PackagePaths.CONTENT_VECTORS)));
        }
    }

    private void questions(int expected) throws SQLException, IOException {
        try (Stream<QuestionRecord> records = pkg.questions()) {
            copy(PackagePaths.QUESTIONS, "questions", expected,
                    List.of("chunk_id", "question_no", "text", "question_sha256"),
                    records, (out, q) -> out.uuid(q.chunkId()).integer(q.questionNo()).text(q.text())
                            .text(q.questionSha256()));
        }
        try (Stream<QuestionRecord> records = pkg.questions();
             Stream<float[]> vectors = pkg.vectors(PackagePaths.QUESTION_VECTORS)) {
            Iterator<float[]> vector = vectors.iterator();
            copy(PackagePaths.QUESTION_VECTORS, "question_vectors", expected,
                    List.of("chunk_id", "question_no", "embedding"),
                    records, (out, q) -> out.uuid(q.chunkId()).integer(q.questionNo())
                            .halfvec(next(vector, PackagePaths.QUESTION_VECTORS)));
        }
    }

    private void images(int expected) throws SQLException, IOException {
        try (Stream<ImageRecord> records = pkg.images()) {
            copy(PackagePaths.IMAGES, "images", expected, List.of("id", "document_id", "page_idx", "file", "sha256",
                    "caption", "title", "kind", "description", "width", "height"),
                    records, (out, i) -> out.uuid(i.id()).uuid(i.documentId()).integer(i.pageIdx()).text(i.file())
                            .text(i.sha256()).text(i.caption()).text(i.title()).text(i.kind()).text(i.description())
                            .integer(i.width()).integer(i.height()));
        }
    }

    private void chunkImages(int expected) throws SQLException, IOException {
        try (Stream<ChunkImageRecord> records = pkg.chunkImages()) {
            copy(PackagePaths.CHUNK_IMAGES, "chunk_images", expected,
                    List.of("chunk_id", "image_id", "via", "position"),
                    records, (out, l) -> out.uuid(l.chunkId()).uuid(l.imageId()).text(l.via().name())
                            .integer(l.position()));
        }
    }

    /** The caller validated the package; the count catches a load that would silently miss records. */
    private <T> void copy(String entry, String table, int expected, List<String> columns, Stream<T> records,
                          BinaryCopy.Row<T> row) throws SQLException, IOException {
        long stored = BinaryCopy.copy(connection, schema + "." + table, columns, records, row);
        if (stored != expected) {
            throw new ReleaseException.Corrupt(entry, stored + " records; the manifest counts " + expected);
        }
    }

    private static float[] next(Iterator<float[]> vectors, String entry) {
        try {
            return vectors.next();
        } catch (NoSuchElementException e) {
            throw new ReleaseException.Corrupt(entry, "fewer vectors than records", e);
        }
    }

    private void execute(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
