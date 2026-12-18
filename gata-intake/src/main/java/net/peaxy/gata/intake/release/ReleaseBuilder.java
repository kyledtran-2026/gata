package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.ChunkImageRecord;
import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.core.release.ChunkRecord;
import net.peaxy.gata.core.release.DocumentRecord;
import net.peaxy.gata.core.release.Evaluation;
import net.peaxy.gata.core.release.EvaluationRecord;
import net.peaxy.gata.core.release.ImageRecord;
import net.peaxy.gata.core.release.ImageVia;
import net.peaxy.gata.core.release.ManifestSigner;
import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.ProjectRecord;
import net.peaxy.gata.core.release.QuestionRecord;
import net.peaxy.gata.core.release.ReleaseFormat;
import net.peaxy.gata.core.release.ReleaseJson;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleaseWriter;
import net.peaxy.gata.core.release.SectionRecord;
import net.peaxy.gata.core.release.SigningKeys;
import net.peaxy.gata.core.release.SpaceInfo;
import net.peaxy.gata.core.util.Hashes;
import net.peaxy.gata.intake.embedding.space.CheckContext;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceRepository;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import net.peaxy.gata.intake.search.EvaluationService;
import net.peaxy.gata.intake.search.EvaluationSet;
import net.peaxy.gata.intake.version.AppVersion;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Writes one release package (docs/release-format.md) and stores it in the object store.
 *
 * <p>All rows are read in one read-only REPEATABLE READ transaction, so the package is a consistent
 * snapshot even while the pipeline keeps working; the included runs are already pinned, so none
 * can be deleted meanwhile. Rows are streamed with a fetch size, so a release of any size is
 * written with one block of rows in memory. Files (sources, converted PDFs, images) are copied
 * after the transaction, from the object store.
 */
@Component
public class ReleaseBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(ReleaseBuilder.class);
    private static final int FETCH_SIZE = 1000;
    /** Office document types whose page numbers refer to a converted PDF, copied when the run stored one. */
    private static final Set<String> CONVERTED = Set.of("doc", "docx", "ppt", "pptx", "odt", "odp", "rtf");
    /** Sources whose top-level items are pages without a file, cited by their link. */
    private static final Set<String> PAGE_SOURCES = Set.of("CONFLUENCE", "JIRA");

    private final JdbcClient rows;
    private final TransactionTemplate snapshot;
    private final ObjectStoreService store;
    private final ReleaseRepository releases;
    private final EmbeddingSpaceService spaces;
    private final EmbeddingSpaceRepository spaceRows;
    private final EvaluationService evaluations;
    private final ReleaseProperties props;
    private final AppVersion version;
    private final @Nullable ManifestSigner signer;

    public ReleaseBuilder(DataSource dataSource, PlatformTransactionManager tm, ObjectStoreService store,
                          ReleaseRepository releases, EmbeddingSpaceService spaces, EmbeddingSpaceRepository spaceRows,
                          EvaluationService evaluations, ReleaseProperties props, AppVersion version) {
        // A JdbcTemplate of its own: a fetch size makes Postgres stream rows inside a transaction.
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setFetchSize(FETCH_SIZE);
        this.rows = JdbcClient.create(template);
        this.snapshot = new TransactionTemplate(tm);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.store = store;
        this.releases = releases;
        this.spaces = spaces;
        this.spaceRows = spaceRows;
        this.evaluations = evaluations;
        this.props = props;
        this.version = version;
        this.signer = loadSigner(props);
    }

    /** The configured signer, if any; its key id is what releases are signed with. */
    public @Nullable String signingKeyId() {
        return signer == null ? null : signer.keyId();
    }

    /** The document facts a package needs beyond its record: where its files are. */
    private record DocumentSource(DocumentRecord record, String sourceKey, String ext, String objectName,
                                  String runPrefix) {
    }

    /** A chunk's image as gata_chunk_images and gata_images give it, before its file is read. */
    private record ImageRow(UUID chunkId, UUID imageId, ImageVia via, UUID documentId, String imageKey, int pageIdx,
                            @Nullable String caption, @Nullable String title, @Nullable String kind,
                            @Nullable String description, int width, int height) {
    }

    /** Builds the package of a BUILDING release, stores it, and marks the release BUILT. */
    public void build(BuildInput in) throws IOException {
        long start = System.nanoTime();
        Path dir = Files.createTempDirectory(props.workDir() == null ? Path.of(System.getProperty("java.io.tmpdir"))
                : Files.createDirectories(props.workDir()), "release-");
        try {
            Path file = dir.resolve(in.name().fileName());
            Written written;
            try (ReleaseWriter w = ReleaseWriter.create(file)) {
                written = write(w, in, dir);
            }
            ReleaseManifest manifest = written.manifest();
            String sha = Hashes.sha256Hex(file);
            long size = Files.size(file);
            String key = props.prefix() + in.project().customerObjectName() + "/" + in.project().objectName()
                    + "/r" + in.name().sequence() + "/" + in.name().fileName();
            store.put(key, file, "application/zip");
            releases.markBuilt(in.releaseId(), ReleaseJson.write(manifest), written.bytes(), written.signature(), key, size,
                    sha, signingKeyId());
            LOG.info("Release {} built: {} documents, {} chunks, {} questions, {} images, {} MB in {} s", in.name(),
                    manifest.counts().documents(), manifest.counts().chunks(), manifest.counts().questions(),
                    manifest.counts().images(), size / (1024 * 1024), (System.nanoTime() - start) / 1_000_000_000);
        } finally {
            deleteQuietly(dir);
        }
    }

    /** The manifest with its bytes and signature exactly as written to the package. */
    private record Written(ReleaseManifest manifest, byte[] bytes, byte @Nullable [] signature) {
    }

    private Written write(ReleaseWriter w, BuildInput in, Path dir) throws IOException {
        UUID release = in.releaseId();
        short spaceId = in.space().id();
        int dimension = in.space().spec().dimension();

        // ---- rows, from one snapshot
        record Snapshot(List<DocumentSource> documents, long sections, long chunks, long contentVectors,
                        long questions, long questionVectors, int maxQuestionNo, List<ImageRow> images) {
        }
        Snapshot s = snapshot.execute(status -> {
            try {
                List<DocumentSource> docs = documents(release);
                w.writeNdjson(PackagePaths.DOCUMENTS, docs.stream().map(DocumentSource::record));
                long sections;
                try (Stream<SectionRecord> st = sections(release)) {
                    sections = w.writeNdjson(PackagePaths.SECTIONS, st);
                }
                long chunks;
                try (Stream<ChunkRecord> st = chunks(release)) {
                    chunks = w.writeNdjson(PackagePaths.CHUNKS, st);
                }
                long contentVectors;
                try (Stream<float[]> st = contentVectors(release, spaceId)) {
                    contentVectors = w.writeVectors(PackagePaths.CONTENT_VECTORS, dimension, st.iterator());
                }
                int[] maxNo = {0};
                long questions;
                try (Stream<QuestionRecord> st = questions(release)) {
                    questions = w.writeNdjson(PackagePaths.QUESTIONS, st.peek(q -> maxNo[0] = Math.max(maxNo[0], q.questionNo())));
                }
                long questionVectors;
                try (Stream<float[]> st = questionVectors(release, spaceId)) {
                    questionVectors = w.writeVectors(PackagePaths.QUESTION_VECTORS, dimension, st.iterator());
                }
                return new Snapshot(docs, sections, chunks, contentVectors, questions, questionVectors, maxNo[0],
                        images(release));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        if (s.contentVectors() != s.chunks() || s.questionVectors() != s.questions()) {
            throw new IllegalStateException("The space lacks vectors of released chunks: " + s.chunks() + " chunks and "
                    + s.contentVectors() + " content vectors, " + s.questions() + " questions and " + s.questionVectors()
                    + " question vectors. Run step 700 for the released documents.");
        }

        // ---- project
        ReleaseRepository.ProjectInfo p = in.project();
        w.writeJson(PackagePaths.PROJECT, new ProjectRecord(p.id(), p.name(), p.objectName(), p.description(),
                in.queryInstruction(), s.maxQuestionNo()));

        // ---- files: sources and the PDFs pages refer to
        for (DocumentSource d : s.documents()) {
            if (d.record().sourceFile() != null) {
                try (InputStream src = store.open(d.sourceKey())) {
                    w.writeFile(d.record().sourceFile(), src);
                }
            }
            String pageFile = d.record().pageFile();
            if (pageFile != null && !pageFile.equals(d.record().sourceFile())) {
                try (InputStream pdf = store.open(ObjectKeys.convertedPdf(d.runPrefix(), d.objectName()))) {
                    w.writeFile(pageFile, pdf);
                }
            }
        }

        // ---- images, scaled once each, stored once per content
        Map<UUID, ImageRecord> images = new LinkedHashMap<>();
        Map<String, String> filesWritten = new LinkedHashMap<>();
        List<ChunkImageRecord> links = new ArrayList<>();
        UUID chunk = null;
        int position = 0;
        for (ImageRow row : s.images()) {
            if (!images.containsKey(row.imageId())) {
                byte[] original;
                try (InputStream in2 = store.open(row.imageKey())) {
                    original = in2.readAllBytes();
                }
                String ext = row.imageKey().substring(row.imageKey().lastIndexOf('.') + 1);
                ImageScaler.Scaled scaled = ImageScaler.scale(original, ext, props.maxEdge(), props.imageQuality(),
                        row.width(), row.height());
                String sha = Hashes.sha256Hex(scaled.bytes());
                String path = PackagePaths.image(sha, scaled.extension());
                if (filesWritten.putIfAbsent(path, sha) == null) {
                    w.writeFile(path, new java.io.ByteArrayInputStream(scaled.bytes()));
                }
                images.put(row.imageId(), new ImageRecord(row.imageId(), row.documentId(), row.pageIdx(), path, sha,
                        row.caption(), row.title(), row.kind(), row.description(), scaled.width(), scaled.height()));
            }
            if (!row.chunkId().equals(chunk)) {
                chunk = row.chunkId();
                position = 0;
            }
            links.add(new ChunkImageRecord(row.chunkId(), row.imageId(), row.via(), ++position));
        }
        w.writeNdjson(PackagePaths.IMAGES, images.values().stream());
        w.writeNdjson(PackagePaths.CHUNK_IMAGES, links.stream());

        // ---- evaluation: the project's set, scored by GATA-IN's own search
        Evaluation evaluation = null;
        String setJson = releases.evaluationSet(p.id()).orElse(null);
        if (setJson != null) {
            EvaluationSet set = evaluations.parse(setJson);
            EvaluationSet own = new EvaluationSet(List.of(p.id()), set.k(), set.modes(), set.questionWeights(),
                    set.maxQuestions(), set.questions());
            EvaluationService.EvaluationReport report = evaluations.evaluate(own);
            List<EvaluationRecord> questions = evaluationRecords(set);
            w.writeNdjson(PackagePaths.EVALUATION, questions.stream());
            evaluation = new Evaluation(questions.size(), report.summary().stream().map(sum -> new Evaluation.Baseline(
                    sum.setting().name(), sum.setting().mode(), sum.setting().questionWeight(),
                    sum.setting().maxQuestions(), report.context().k(), hitRates(sum.scores().hitRate()),
                    sum.scores().mrr(), sum.scores().missed())).toList());
        }

        // ---- the check GATA-CHAT will run: the server must still reproduce the space's canaries
        spaces.requirePassingCheck(spaceId, CheckContext.MANUAL);
        EmbeddingSpace space = in.space();
        SpaceInfo spaceInfo = SpaceInfo.of(space.spec(), space.canaryQuerySpec().template(),
                space.canaryQuerySpec().instruction(), spaceRows.canaries(spaceId), space.minCanaryCosine());

        ReleaseManifest manifest = new ReleaseManifest(ReleaseFormat.RELEASE, ReleaseFormat.VERSION, release, in.name(),
                in.name().sequence(), in.channel(), in.decision().complete(), in.createdAt(),
                new ReleaseManifest.Producer("gata-intake", version.version()),
                new ReleaseManifest.Owner(p.customerId(), p.customerName(), p.customerObjectName()),
                new ReleaseManifest.Owner(p.id(), p.name(), p.objectName()), spaceInfo,
                new ReleaseManifest.Counts(s.documents().size(), (int) s.sections(), (int) s.chunks(),
                        (int) s.questions(), images.size(), links.size()),
                in.decision().excluded().stream().map(e -> new ReleaseManifest.Excluded(e.candidate().documentId(),
                        e.candidate().title(), e.reason())).toList(),
                evaluation, ReleaseManifest.FeedbackScale.DEFAULT, w.entries());
        byte[] bytes = w.writeManifest(manifest);
        byte[] signature = signer == null ? null : signer.signatureEntry(bytes);
        if (signature != null) {
            w.writeSignature(signature);
        }
        return new Written(manifest, bytes, signature);
    }

    // ---------------------------------------------------------------- rows

    private static final String RELEASED = """
            JOIN gata_release_documents rd ON rd.run_id = %s AND rd.release_id = :release AND rd.included""";

    private List<DocumentSource> documents(UUID release) {
        return rows.sql("""
                        SELECT d.id, rd.version_no, rd.version_id, rd.run_id, rd.required, d.original_filename,
                               d.source_url, d.source_path, d.parent_document_id, d.file_ext, d.object_name,
                               v.version_token, v.source_modified_at, v.content_type, v.source_key,
                               r.object_prefix, s.type AS source_type
                        FROM gata_release_documents rd
                        JOIN gata_documents d ON d.id = rd.document_id
                        JOIN gata_document_versions v ON v.id = rd.version_id
                        JOIN gata_ingestion_runs r ON r.id = rd.run_id
                        JOIN gata_sources s ON s.id = d.source_id
                        WHERE rd.release_id = :release AND rd.included
                        ORDER BY d.id
                        """)
                .param("release", release)
                .query((rs, n) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    String filename = rs.getString("original_filename");
                    String ext = rs.getString("file_ext");
                    UUID parent = rs.getObject("parent_document_id", UUID.class);
                    // A Confluence page or Jira issue has no file of its own: it is cited by its link.
                    boolean hasFile = !(PAGE_SOURCES.contains(rs.getString("source_type")) && parent == null);
                    String named = filename.toLowerCase().endsWith("." + ext) ? filename : filename + "." + ext;
                    String sourceFile = hasFile ? PackagePaths.source(id, named) : null;
                    String pageFile = ext.equals("pdf") ? sourceFile
                            : CONVERTED.contains(ext) && convertedExists(rs.getString("object_prefix"), rs.getString("object_name"))
                            ? PackagePaths.converted(id) : null;
                    Timestamp modified = rs.getTimestamp("source_modified_at");
                    DocumentRecord record = new DocumentRecord(id, rs.getInt("version_no"),
                            rs.getObject("version_id", UUID.class), rs.getObject("run_id", UUID.class), filename,
                            rs.getString("source_url"), rs.getString("source_path"), parent,
                            rs.getString("version_token"), modified == null ? null : modified.toInstant(),
                            rs.getString("content_type"), filename, null, rs.getBoolean("required"), sourceFile, pageFile);
                    return new DocumentSource(record, rs.getString("source_key"), ext, rs.getString("object_name"),
                            rs.getString("object_prefix"));
                })
                .list();
    }

    private boolean convertedExists(String runPrefix, String objectName) {
        return store.head(ObjectKeys.convertedPdf(runPrefix, objectName)).isPresent();
    }

    private Stream<SectionRecord> sections(UUID release) {
        return rows.sql("""
                        SELECT rd.document_id, s.section_no, s.parent_no, s.kind, s.number, s.title, s.heading,
                               s.section_path, s.depth, s.first_ordinal, s.last_ordinal, s.subtree_first_ordinal,
                               s.subtree_last_ordinal, s.first_page_idx, s.last_page_idx
                        FROM gata_sections s
                        """ + RELEASED.formatted("s.ingestion_run_id") + """

                        ORDER BY rd.document_id, s.section_no
                        """)
                .param("release", release)
                .query((rs, n) -> new SectionRecord(rs.getObject("document_id", UUID.class), rs.getInt("section_no"),
                        integer(rs, "parent_no"), rs.getString("kind"), rs.getString("number"), rs.getString("title"),
                        rs.getString("heading"), rs.getString("section_path"), rs.getInt("depth"),
                        integer(rs, "first_ordinal"), integer(rs, "last_ordinal"), integer(rs, "subtree_first_ordinal"),
                        integer(rs, "subtree_last_ordinal"), integer(rs, "first_page_idx"), integer(rs, "last_page_idx")))
                .stream();
    }

    private Stream<ChunkRecord> chunks(UUID release) {
        return rows.sql("""
                        SELECT c.id, c.document_id, rd.version_no, c.ordinal, c.kind, c.section_no, c.section_path,
                               c.header, c.text, c.token_count, c.first_page_idx, c.last_page_idx, c.page_labels,
                               c.embed_sha256
                        FROM gata_chunks c
                        """ + RELEASED.formatted("c.ingestion_run_id") + """

                        ORDER BY c.document_id, c.ordinal
                        """)
                .param("release", release)
                .query((rs, n) -> new ChunkRecord(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
                        rs.getInt("version_no"), rs.getInt("ordinal"), ChunkKind.valueOf(rs.getString("kind")),
                        rs.getInt("section_no"), rs.getString("section_path"), rs.getString("header"), rs.getString("text"),
                        rs.getInt("token_count"), rs.getInt("first_page_idx"), rs.getInt("last_page_idx"),
                        strings(rs.getArray("page_labels")), rs.getString("embed_sha256")))
                .stream();
    }

    /** One CONTENT vector per chunk, in the order of {@link #chunks}. */
    private Stream<float[]> contentVectors(UUID release, short spaceId) {
        return rows.sql("""
                        SELECT e.embedding::real[] AS v
                        FROM gata_chunks c
                        """ + RELEASED.formatted("c.ingestion_run_id") + """

                        JOIN gata_chunk_embeddings e ON e.chunk_id = c.id AND e.space_id = :space AND e.variant = 'CONTENT'
                        ORDER BY c.document_id, c.ordinal
                        """)
                .param("release", release).param("space", spaceId)
                .query(VECTOR).stream();
    }

    private Stream<QuestionRecord> questions(UUID release) {
        return rows.sql("""
                        SELECT q.chunk_id, q.question_no, q.question, q.question_sha256
                        FROM gata_chunk_questions q
                        JOIN gata_chunks c ON c.id = q.chunk_id
                        """ + RELEASED.formatted("c.ingestion_run_id") + """

                        ORDER BY c.document_id, c.ordinal, q.question_no
                        """)
                .param("release", release)
                .query((rs, n) -> new QuestionRecord(rs.getObject("chunk_id", UUID.class), rs.getInt("question_no"),
                        rs.getString("question"), rs.getString("question_sha256")))
                .stream();
    }

    /** One QUESTION vector per question, in the order of {@link #questions}. */
    private Stream<float[]> questionVectors(UUID release, short spaceId) {
        return rows.sql("""
                        SELECT e.embedding::real[] AS v
                        FROM gata_chunk_questions q
                        JOIN gata_chunks c ON c.id = q.chunk_id
                        """ + RELEASED.formatted("c.ingestion_run_id") + """

                        JOIN gata_chunk_embeddings e ON e.chunk_id = q.chunk_id AND e.space_id = :space
                             AND e.variant = 'QUESTION' AND e.variant_no = q.question_no
                        ORDER BY c.document_id, c.ordinal, q.question_no
                        """)
                .param("release", release).param("space", spaceId)
                .query(VECTOR).stream();
    }

    /** Images of the released chunks, in chunk order and then by strength and document order. */
    private List<ImageRow> images(UUID release) {
        return rows.sql("""
                        SELECT ci.chunk_id, ci.image_id, ci.via, c.document_id, ci.image_key, ci.page_idx, ci.caption,
                               ci.title, ci.kind, i.description, ci.width, ci.height
                        FROM gata_chunk_images ci
                        JOIN gata_chunks c ON c.id = ci.chunk_id
                        """ + RELEASED.formatted("c.ingestion_run_id") + """

                        JOIN gata_images i ON i.id = ci.image_id
                        ORDER BY c.document_id, c.ordinal, ci.via_rank, ci.element_index
                        """)
                .param("release", release)
                .query((rs, n) -> new ImageRow(rs.getObject("chunk_id", UUID.class), rs.getObject("image_id", UUID.class),
                        ImageVia.valueOf(rs.getString("via")), rs.getObject("document_id", UUID.class),
                        rs.getString("image_key"), Math.max(0, rs.getInt("page_idx")), rs.getString("caption"),
                        rs.getString("title"), rs.getString("kind"), rs.getString("description"), rs.getInt("width"),
                        rs.getInt("height")))
                .list();
    }

    private static final RowMapper<float[]> VECTOR = (rs, n) -> {
        Object values = rs.getArray("v").getArray();
        if (values instanceof float[] f) {
            return f;
        }
        Float[] boxed = (Float[]) values;
        float[] v = new float[boxed.length];
        for (int i = 0; i < v.length; i++) {
            v[i] = boxed[i];
        }
        return v;
    };

    // ---------------------------------------------------------------- helpers

    private static List<EvaluationRecord> evaluationRecords(EvaluationSet set) {
        List<EvaluationRecord> out = new ArrayList<>();
        List<EvaluationSet.Question> questions = set.questions() == null ? List.of() : set.questions();
        for (int i = 0; i < questions.size(); i++) {
            EvaluationSet.Question q = questions.get(i);
            if (q.question() == null || q.expect() == null) {
                continue;  // The evaluation service skips these too.
            }
            EvaluationSet.Expect e = q.expect();
            out.add(new EvaluationRecord(q.id() == null || q.id().isBlank() ? "q" + (i + 1) : q.id(), q.question(),
                    q.group(), new EvaluationRecord.Expect(e.pages(), e.sections(), e.contains(), e.documents())));
        }
        return out;
    }

    /** "@5" → 5; cutoffs that are not a number of results are left out. */
    private static SortedMap<Integer, Double> hitRates(Map<String, Double> byCutoff) {
        SortedMap<Integer, Double> out = new TreeMap<>();
        byCutoff.forEach((k, v) -> {
            String n = k.startsWith("@") ? k.substring(1) : k;
            if (n.chars().allMatch(Character::isDigit) && !n.isEmpty()) {
                out.put(Integer.parseInt(n), v);
            }
        });
        return out;
    }

    private static @Nullable Integer integer(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v;
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }

    private static @Nullable ManifestSigner loadSigner(ReleaseProperties props) {
        if (props.signingKey() == null) {
            LOG.info("No release signing key configured: releases are unsigned");
            return null;
        }
        try {
            ManifestSigner signer = new ManifestSigner(SigningKeys.loadKeyPair(props.signingKey(), props.signingPublicKey()));
            LOG.info("Releases are signed with key {}", signer.keyId());
            return signer;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the release signing key", e);
        }
    }

    private static void deleteQuietly(Path dir) {
        try (Stream<Path> all = Files.walk(dir)) {
            all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException e) {
            LOG.warn("Could not delete {}: {}", dir, e.toString());
        }
    }
}
