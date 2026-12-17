package net.peaxy.gata.chat.core.store;

import net.peaxy.gata.core.embedding.Canary;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.ChunkImageRecord;
import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.core.release.ChunkRecord;
import net.peaxy.gata.core.release.DocumentRecord;
import net.peaxy.gata.core.release.EmbedText;
import net.peaxy.gata.core.release.Evaluation;
import net.peaxy.gata.core.release.EvaluationRecord;
import net.peaxy.gata.core.release.ImageRecord;
import net.peaxy.gata.core.release.ImageVia;
import net.peaxy.gata.core.release.ManifestSigner;
import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.ProjectRecord;
import net.peaxy.gata.core.release.QuestionRecord;
import net.peaxy.gata.core.release.ReleaseFormat;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleaseName;
import net.peaxy.gata.core.release.ReleaseWriter;
import net.peaxy.gata.core.release.SectionRecord;
import net.peaxy.gata.core.release.SpaceInfo;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.core.util.Hashes;
import net.peaxy.gata.core.util.UuidV7;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

/**
 * A release package for store tests, as mutable parts: a test changes one and writes the package.
 * It is written with gata-core's own writer, and {@code SampleReleaseTest} runs gata-core's
 * validator on it, so a store is tested with what GATA-Intake could have published.
 */
public final class SampleRelease {

    /** What the release's canary says; a server that reproduces it answers with {@code axis(0)}. */
    public static final String CANARY = "Torque the drain plug.";

    private static final byte[] PNG = "PNG test image".getBytes(StandardCharsets.UTF_8);

    public final UUID id = UuidV7.next();
    public final int sequence;
    public final int dimension;
    public ProjectRecord project;
    public final List<DocumentRecord> documents = new ArrayList<>();
    public final List<SectionRecord> sections = new ArrayList<>();
    public final List<ChunkRecord> chunks = new ArrayList<>();
    public final List<float[]> contentVectors = new ArrayList<>();
    public final List<QuestionRecord> questions = new ArrayList<>();
    public final List<float[]> questionVectors = new ArrayList<>();
    public final List<ImageRecord> images = new ArrayList<>();
    public final List<ChunkImageRecord> chunkImages = new ArrayList<>();
    public final List<EvaluationRecord> evaluation = new ArrayList<>();
    public final List<Evaluation.Baseline> baseline = new ArrayList<>();
    public Channel channel = Channel.QA;
    /** The content of every source file. Its hash differs between releases when a test changes it. */
    public byte[] pdf = "%PDF-1.7 test".getBytes(StandardCharsets.UTF_8);
    public @Nullable ManifestSigner signer;

    private SampleRelease(UUID projectId, int sequence, int dimension, int questionsPerChunk) {
        this.sequence = sequence;
        this.dimension = dimension;
        String idEnd = projectId.toString().substring(28);
        this.project = new ProjectRecord(projectId, "Manuals " + idEnd, "manuals-" + idEnd, null,
                "Instruction of release " + sequence, questionsPerChunk);
    }

    /**
     * A pump manual with a section inside a section, and an attached note. Content vectors point along
     * one axis per chunk, in the order of {@link #chunks}; question 1 of a chunk points along the same
     * axis, question 2 along the next chunk's.
     */
    public static SampleRelease small(UUID projectId, int sequence) {
        SampleRelease r = new SampleRelease(projectId, sequence, 4, 2);
        UUID manual = UuidV7.next();
        UUID note = UuidV7.next();
        String source = PackagePaths.source(manual, "TM-1234.pdf");
        r.documents.add(new DocumentRecord(manual, 3, UUID.randomUUID(), UUID.randomUUID(), "TM-1234 Pump Manual", null,
                "manuals", null, "etag-1", Instant.parse("2026-12-01T08:00:00.123456Z"), "application/pdf",
                "TM-1234.pdf", 12, true, source, source));
        r.documents.add(new DocumentRecord(note, 1, UUID.randomUUID(), UUID.randomUUID(), "Pump notes", "https://wiki/x",
                "Space > Pump", manual, null, null, null, "notes.html", null, false, null, null));
        r.sections.add(new SectionRecord(manual, 0, null, "ROOT", null, "", "", "", 0, null, null, 1, 3, 0, 2));
        r.sections.add(new SectionRecord(manual, 1, 0, "NUMBERED", "1", "Pump", "1 Pump", "1 Pump", 1, 1, 1, 1, 3, 0, 2));
        r.sections.add(new SectionRecord(manual, 2, 1, "NUMBERED", "1.1", "Filter", "1.1 Filter", "1 Pump > 1.1 Filter",
                2, 2, 3, 2, 3, 1, 2));
        r.sections.add(new SectionRecord(note, 0, null, "ROOT", null, "", "", "", 0, 1, 1, 1, 1, 0, 0));
        r.chunk(manual, 3, 1, 1, "1 Pump", "Remove the pump from its housing.", List.of("1-1"));
        r.chunk(manual, 3, 2, 2, "1 Pump > 1.1 Filter", "Install filter element MS51957-28 with a new gasket.",
                List.of("1-2", "1-3"));
        r.chunk(manual, 3, 3, 2, "1 Pump > 1.1 Filter", "Torque the drain plug to 35 lb-in. Löctite “blue” 100%_A.",
                List.of("1-3"));
        r.chunk(note, 1, 1, 0, "", "The filter gasket is often forgotten.", List.of());
        for (int i = 0; i < r.chunks.size(); i++) {
            r.contentVectors.add(r.axis(i));
            r.question(i, 1, "What does step " + i + " say?", r.axis(i));
            r.question(i, 2, "What comes before step " + (i + 1) + "?", r.axis((i + 1) % 4));
        }
        String sha = Hashes.sha256Hex(PNG);
        for (String title : List.of("Pump", "Filter")) {
            r.images.add(new ImageRecord(UuidV7.next(), manual, 0, PackagePaths.image(sha, "png"), sha,
                    "Figure 1-1 " + title, title, "DIAGRAM", null, 640, 480));
        }
        r.chunkImages.add(new ChunkImageRecord(r.chunks.get(0).id(), r.images.get(1).id(), ImageVia.CONTAINS, 1));
        r.chunkImages.add(new ChunkImageRecord(r.chunks.get(0).id(), r.images.get(0).id(), ImageVia.REFERENCES, 2));
        return r;
    }

    /**
     * Adds an evaluation set the sample answers: each question's vector is that of one chunk, and the
     * chunk has the text it expects. GATA-Intake would score every setting 1.
     */
    public SampleRelease withEvaluation() {
        evaluation.add(new EvaluationRecord("filter", "Which filter element is installed?", null,
                new EvaluationRecord.Expect(List.of(), List.of(), List.of("ms51957-28"), List.of("TM-1234"))));
        evaluation.add(new EvaluationRecord("plug", "How tight is the drain plug?", "pdf",
                new EvaluationRecord.Expect(List.of("1-3"), List.of(), List.of(), List.of())));
        for (SearchMode mode : List.of(SearchMode.VECTOR, SearchMode.HYBRID)) {
            baseline.add(new Evaluation.Baseline(mode + " w0.9 q2", mode, 0.9, 2, 5,
                    new TreeMap<>(Map.of(1, 1.0, 3, 1.0, 5, 1.0)), 1.0, 0));
        }
        return this;
    }

    /** What a correct embedding server answers for this release's canary and evaluation questions. */
    public float[] embed(String input) {
        return axis(input.contains("filter element") ? 1 : input.contains("drain plug?") ? 2 : 0);
    }

    /** One document of random chunks, for what only shows at size. The same seed gives the same content. */
    public static SampleRelease generated(UUID projectId, int chunks, int questionsPerChunk, int dimension, long seed) {
        SampleRelease r = new SampleRelease(projectId, 1, dimension, questionsPerChunk);
        Random random = new Random(seed);
        UUID document = UuidV7.next();
        r.documents.add(new DocumentRecord(document, 1, UUID.randomUUID(), UUID.randomUUID(), "Generated", null, null, null,
                null, null, "text/plain", "generated.txt", null, true, null, null));
        r.sections.add(new SectionRecord(document, 0, null, "ROOT", null, "", "", "", 0, 1, chunks, 1, chunks, 0, 0));
        for (int i = 0; i < chunks; i++) {
            StringBuilder text = new StringBuilder("Part PN-" + (100_000 + i) + ".");
            for (int w = 0; w < 150; w++) {
                text.append(" word").append((int) (3000 * Math.pow(random.nextDouble(), 3)));
            }
            r.chunk(document, 1, i + 1, 0, "", text.toString(), List.of());
            float[] vector = random(random, dimension);
            r.contentVectors.add(vector);
            for (int q = 1; q <= questionsPerChunk; q++) {
                r.question(i, q, "Question " + q + " about part " + i + "?", near(vector, random));
            }
        }
        return r;
    }

    private void chunk(UUID document, int version, int ordinal, int section, String path, String text, List<String> labels) {
        String header = path.isEmpty() ? "" : "TM-1234 Pump Manual\n" + path;
        chunks.add(new ChunkRecord(UuidV7.next(), document, version, ordinal, ChunkKind.TEXT, section, path, header, text,
                12, 0, 0, labels, EmbedText.sha256(header, text)));
    }

    private void question(int chunk, int number, String text, float[] vector) {
        questions.add(new QuestionRecord(chunks.get(chunk).id(), number, text, Hashes.sha256Hex(text)));
        questionVectors.add(vector);
    }

    /** The unit vector along one axis. */
    public float[] axis(int i) {
        float[] v = new float[dimension];
        v[i] = 1;
        return v;
    }

    private static float[] random(Random random, int dimension) {
        float[] v = new float[dimension];
        for (int i = 0; i < dimension; i++) {
            v[i] = (float) random.nextGaussian();
        }
        return normalize(v);
    }

    /** A vector closer to {@code v} than random ones are: their cosine is about 0.8. */
    public static float[] near(float[] v, Random random) {
        float[] noise = random(random, v.length);
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = v[i] + 0.75f * noise[i];
        }
        return normalize(out);
    }

    private static float[] normalize(float[] v) {
        double sum = 0;
        for (float f : v) {
            sum += (double) f * f;
        }
        for (int i = 0; i < v.length; i++) {
            v[i] /= (float) Math.sqrt(sum);
        }
        return v;
    }

    public Path write(Path dir) throws IOException {
        Path file = dir.resolve(id + ReleaseFormat.FILE_SUFFIX);
        Files.deleteIfExists(file);
        try (ReleaseWriter w = ReleaseWriter.create(file)) {
            w.writeJson(PackagePaths.PROJECT, project);
            w.writeNdjson(PackagePaths.DOCUMENTS, documents.stream());
            w.writeNdjson(PackagePaths.SECTIONS, sections.stream());
            w.writeNdjson(PackagePaths.CHUNKS, chunks.stream());
            w.writeNdjson(PackagePaths.QUESTIONS, questions.stream());
            w.writeNdjson(PackagePaths.IMAGES, images.stream());
            w.writeNdjson(PackagePaths.CHUNK_IMAGES, chunkImages.stream());
            w.writeVectors(PackagePaths.CONTENT_VECTORS, dimension, contentVectors.iterator());
            w.writeVectors(PackagePaths.QUESTION_VECTORS, dimension, questionVectors.iterator());
            for (DocumentRecord d : documents) {
                if (d.sourceFile() != null) {
                    w.writeFile(d.sourceFile(), new ByteArrayInputStream(pdf));
                }
            }
            if (!images.isEmpty()) {
                w.writeFile(images.getFirst().file(), new ByteArrayInputStream(PNG));
            }
            if (!evaluation.isEmpty()) {
                w.writeNdjson(PackagePaths.EVALUATION, evaluation.stream());
            }
            w.finish(manifest(w.entries()), signer);
        }
        return file;
    }

    private ReleaseManifest manifest(List<ReleaseManifest.FileEntry> entries) {
        var spec = EmbeddingSpec.of("test/model", "1", dimension, EmbeddingSpec.Pooling.LAST_TOKEN, true, "{text}",
                "b".repeat(64));
        var space = SpaceInfo.of(spec, "Instruct: {instruction}\nQuery:{query}", "Find the passage",
                List.of(new Canary(1, Canary.Role.DOCUMENT, CANARY, axis(0))), 0.995);
        return new ReleaseManifest(ReleaseFormat.RELEASE, ReleaseFormat.VERSION, id,
                new ReleaseName("acme-0194f2c3", project.objectName(), sequence), sequence, channel, true,
                Instant.parse("2026-12-15T18:04:11Z"), new ReleaseManifest.Producer("gata-intake", "test"),
                new ReleaseManifest.Owner(UUID.fromString("0194f2c3-0000-7000-8000-000000000001"), "Acme", "acme-0194f2c3"),
                new ReleaseManifest.Owner(project.id(), project.name(), project.objectName()), space,
                new ReleaseManifest.Counts(documents.size(), sections.size(), chunks.size(), questions.size(),
                        images.size(), chunkImages.size()),
                List.of(), evaluation.isEmpty() ? null : new Evaluation(evaluation.size(), baseline), ReleaseManifest.FeedbackScale.DEFAULT, entries);
    }
}
