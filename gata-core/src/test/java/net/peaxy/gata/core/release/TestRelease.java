package net.peaxy.gata.core.release;

import net.peaxy.gata.core.util.Hashes;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * A small, valid release as mutable parts: two documents (the second an attachment of the first),
 * their sections, two chunks each with two questions, one image, an evaluation set, and unit
 * vectors of the fixtures' 4-dimensional space. A test changes one part and writes the package.
 */
final class TestRelease {

    static final UUID DOC_A = UUID.fromString("0194f2c3-0000-7000-8000-00000000000a");
    static final UUID DOC_B = UUID.fromString("0194f2c3-0000-7000-8000-00000000000b");
    static final byte[] PDF = "%PDF-1.7 test".getBytes(StandardCharsets.UTF_8);
    static final byte[] PNG = "PNG test image".getBytes(StandardCharsets.UTF_8);

    ProjectRecord project = new ProjectRecord(ReleaseFixtures.PROJECT, "Manuals", "manuals-0194f2c3", null,
            "Given a maintenance question, retrieve the passages that answer it", 2);
    List<DocumentRecord> documents = new ArrayList<>();
    List<SectionRecord> sections = new ArrayList<>();
    List<ChunkRecord> chunks = new ArrayList<>();
    List<QuestionRecord> questions = new ArrayList<>();
    List<ImageRecord> images = new ArrayList<>();
    List<ChunkImageRecord> chunkImages = new ArrayList<>();
    List<EvaluationRecord> evaluation = new ArrayList<>();
    List<float[]> contentVectors = new ArrayList<>();
    List<float[]> questionVectors = new ArrayList<>();
    List<ReleaseManifest.Excluded> excluded = new ArrayList<>();
    Map<String, byte[]> files = new java.util.LinkedHashMap<>();
    Channel channel = Channel.QA;
    FormatVersion formatVersion = ReleaseFormat.VERSION;
    /** Applied to the manifest's counts, to write a manifest that disagrees with the records. */
    Function<ReleaseManifest.Counts, ReleaseManifest.Counts> counts = c -> c;

    TestRelease() {
        String source = PackagePaths.source(DOC_A, "TM-1234.pdf");
        files.put(source, PDF);
        documents.add(new DocumentRecord(DOC_A, 3, UUID.randomUUID(), UUID.randomUUID(), "TM-1234 Pump Manual", null,
                "manuals", null, "etag-1", Instant.parse("2026-12-01T08:00:00Z"), "application/pdf", "TM-1234.pdf", 12,
                true, source, source));
        documents.add(new DocumentRecord(DOC_B, 1, UUID.randomUUID(), UUID.randomUUID(), "Pump notes", "https://wiki/x",
                "Space > Pump", DOC_A, "7", null, "text/html", "notes.html", null, false, null, null));
        for (UUID doc : List.of(DOC_A, DOC_B)) {
            sections.add(new SectionRecord(doc, 0, null, "ROOT", null, "", "", "", 0, null, null, 1, 2, 0, 1));
            sections.add(new SectionRecord(doc, 1, 0, "NUMBERED", "1", "Pump", "1 Pump", "1 Pump", 1, 1, 2, 1, 2, 0, 1));
            int version = doc.equals(DOC_A) ? 3 : 1;
            for (int ordinal = 1; ordinal <= 2; ordinal++) {
                String header = "Manual " + doc + "\n1 Pump";
                String text = "Step " + ordinal + " of the pump procedure for " + doc + ".";
                UUID chunkId = UUID.randomUUID();
                chunks.add(new ChunkRecord(chunkId, doc, version, ordinal, ChunkKind.TEXT, 1, "1 Pump", header, text,
                        12, 0, 1, List.of("1-1", "1-2"), EmbedText.sha256(header, text)));
                contentVectors.add(unit(ordinal, doc.equals(DOC_A) ? 0 : 1));
                for (int q = 1; q <= 2; q++) {
                    String question = "Question " + q + " about step " + ordinal + "?";
                    questions.add(new QuestionRecord(chunkId, q, question, Hashes.sha256Hex(question)));
                    questionVectors.add(unit(q, ordinal + 1));
                }
            }
        }
        String sha = Hashes.sha256Hex(PNG);
        String image = PackagePaths.image(sha, "png");
        files.put(image, PNG);
        UUID imageId = UUID.randomUUID();
        images.add(new ImageRecord(imageId, DOC_A, 0, image, sha, "Figure 1-1 Pump", "Pump", "DIAGRAM", "A pump.", 640, 480));
        chunkImages.add(new ChunkImageRecord(chunks.get(0).id(), imageId, ImageVia.CONTAINS, 1));
        evaluation.add(new EvaluationRecord("pump-step", "What is step 1 of the pump procedure?", null,
                new EvaluationRecord.Expect(List.of("1-1"), null, null, null)));
    }

    /** Writes the package to {@code dir}/release.gata.zip. */
    Path write(Path dir) throws IOException {
        Path file = dir.resolve("release" + ReleaseFormat.FILE_SUFFIX);
        Files.deleteIfExists(file);
        try (ReleaseWriter w = ReleaseWriter.create(file)) {
            w.writeJson(PackagePaths.PROJECT, project);
            w.writeNdjson(PackagePaths.DOCUMENTS, documents.stream());
            w.writeNdjson(PackagePaths.SECTIONS, sections.stream());
            w.writeNdjson(PackagePaths.CHUNKS, chunks.stream());
            w.writeNdjson(PackagePaths.QUESTIONS, questions.stream());
            w.writeNdjson(PackagePaths.IMAGES, images.stream());
            w.writeNdjson(PackagePaths.CHUNK_IMAGES, chunkImages.stream());
            if (!evaluation.isEmpty()) {
                w.writeNdjson(PackagePaths.EVALUATION, evaluation.stream());
            }
            int dimension = ReleaseFixtures.spec().dimension();
            w.writeVectors(PackagePaths.CONTENT_VECTORS, dimension, contentVectors.iterator());
            w.writeVectors(PackagePaths.QUESTION_VECTORS, dimension, questionVectors.iterator());
            for (Map.Entry<String, byte[]> f : files.entrySet()) {
                w.writeFile(f.getKey(), new ByteArrayInputStream(f.getValue()));
            }
            w.writeManifest(manifest(w.entries()));
        }
        return file;
    }

    ReleaseManifest manifest(List<ReleaseManifest.FileEntry> entries) {
        ReleaseManifest.Counts c = counts.apply(new ReleaseManifest.Counts(documents.size(), sections.size(),
                chunks.size(), questions.size(), images.size(), chunkImages.size()));
        Evaluation eval = evaluation.isEmpty() ? null : new Evaluation(evaluation.size(),
                ReleaseFixtures.evaluation().baseline());
        return new ReleaseManifest(ReleaseFormat.RELEASE, formatVersion, ReleaseFixtures.RELEASE,
                new ReleaseName("acme-0194f2c3", "manuals-0194f2c3", 14), 14, channel, excluded.isEmpty(),
                Instant.parse("2026-12-15T18:04:11Z"), new ReleaseManifest.Producer("gata-intake", "test"),
                ReleaseFixtures.customer(), ReleaseFixtures.project(), ReleaseFixtures.space(), c, excluded, eval,
                ReleaseManifest.FeedbackScale.DEFAULT, entries);
    }

    /**
     * Copies a package entry by entry, replacing, adding or dropping entries without touching the
     * manifest: the way a package is damaged in transit or by hand.
     */
    static void rewrite(Path zip, Map<String, Function<byte[], byte[]>> change, Map<String, byte[]> add,
                        Set<String> drop) throws IOException {
        Path copy = zip.resolveSibling(zip.getFileName() + ".tmp");
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip));
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(copy))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                if (drop.contains(e.getName())) {
                    continue;
                }
                byte[] bytes = in.readAllBytes();
                Function<byte[], byte[]> f = change.get(e.getName());
                out.putNextEntry(new ZipEntry(e.getName()));
                out.write(f == null ? bytes : f.apply(bytes));
                out.closeEntry();
            }
            for (Map.Entry<String, byte[]> a : add.entrySet()) {
                out.putNextEntry(new ZipEntry(a.getKey()));
                out.write(a.getValue());
                out.closeEntry();
            }
        }
        Files.move(copy, zip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    static void writeBytes(Path file, byte[] bytes) throws IOException {
        try (OutputStream out = Files.newOutputStream(file)) {
            out.write(bytes);
        }
    }

    static byte[] readEntry(Path zip, String name) throws IOException {
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                if (e.getName().equals(name)) {
                    return in.readAllBytes();
                }
            }
        }
        throw new IllegalArgumentException(name);
    }

    static InputStream stream(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }

    /** A unit vector with 1 in position a and 0.5 in position b (normalized), distinct per (a, b). */
    static float[] unit(int a, int b) {
        float[] v = new float[4];
        v[a % 4] += 1f;
        v[b % 4] += 0.5f;
        double norm = VectorCodec.norm(v);
        for (int i = 0; i < 4; i++) {
            v[i] = (float) (v[i] / norm);
        }
        return v;
    }
}
