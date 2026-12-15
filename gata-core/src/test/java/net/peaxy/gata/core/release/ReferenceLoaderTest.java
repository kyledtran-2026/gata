package net.peaxy.gata.core.release;

import net.peaxy.gata.core.embedding.Vectors;
import net.peaxy.gata.core.release.source.DirectoryReleaseSource;
import net.peaxy.gata.core.release.source.ReleaseRef;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The verification harness: a GATA-CHAT reduced to its essentials, built on the package alone. It
 * takes a release from a sideload folder, verifies and validates it, loads it into memory, answers
 * queries by brute-force cosine over the decoded float16 vectors plus a keyword score fused by
 * reciprocal rank, and scores the release's evaluation set against the manifest's baseline. It
 * needs no Postgres and no GATA-IN: what it needs is in the package, so the contract is enough.
 */
class ReferenceLoaderTest {

    /** An in-memory release: chunks with their vectors, and each chunk's question vectors. */
    static final class ReferenceIndex {

        record Chunk(ChunkRecord record, float[] vector, List<float[]> questions) {
        }

        final ReleaseManifest manifest;
        final List<Chunk> chunks = new ArrayList<>();
        final Map<UUID, String> filenames = new HashMap<>();
        final List<EvaluationRecord> evaluation;

        ReferenceIndex(ReleasePackage pkg) throws IOException {
            this.manifest = pkg.manifest();
            try (Stream<DocumentRecord> docs = pkg.documents()) {
                docs.forEach(d -> filenames.put(d.id(), d.originalFilename()));
            }
            List<ChunkRecord> records;
            List<float[]> vectors;
            try (Stream<ChunkRecord> c = pkg.chunks(); Stream<float[]> v = pkg.vectors(PackagePaths.CONTENT_VECTORS)) {
                records = c.toList();
                vectors = v.toList();
            }
            Map<UUID, List<float[]>> questions = new HashMap<>();
            try (Stream<QuestionRecord> q = pkg.questions(); Stream<float[]> v = pkg.vectors(PackagePaths.QUESTION_VECTORS)) {
                var qs = q.iterator();
                var vs = v.iterator();
                while (qs.hasNext()) {
                    questions.computeIfAbsent(qs.next().chunkId(), id -> new ArrayList<>()).add(vs.next());
                }
            }
            for (int i = 0; i < records.size(); i++) {
                chunks.add(new Chunk(records.get(i), vectors.get(i), questions.getOrDefault(records.get(i).id(), List.of())));
            }
            try (Stream<EvaluationRecord> e = pkg.evaluation()) {
                evaluation = e.toList();
            }
        }

        /** Hybrid search: content cosine, best question cosine, and keyword overlap, fused by RRF (k = 60). */
        List<ChunkRecord> search(String text, float[] query, int k) {
            Map<Chunk, Double> fused = new HashMap<>();
            fuse(fused, rank(c -> Vectors.cosine(query, c.vector())));
            fuse(fused, rank(c -> c.questions().stream().mapToDouble(q -> Vectors.cosine(query, q)).max().orElse(-1)));
            fuse(fused, rank(c -> keyword(text, c.record().embedText())));
            return fused.entrySet().stream()
                    .sorted(Map.Entry.<Chunk, Double>comparingByValue().reversed())
                    .limit(k).map(e -> e.getKey().record()).toList();
        }

        private List<Chunk> rank(Function<Chunk, Double> score) {
            return chunks.stream().filter(c -> score.apply(c) > 0)
                    .sorted(Comparator.comparing(score).reversed()).toList();
        }

        private static void fuse(Map<Chunk, Double> fused, List<Chunk> ranked) {
            for (int i = 0; i < ranked.size(); i++) {
                fused.merge(ranked.get(i), 1.0 / (60 + i + 1), Double::sum);
            }
        }

        /** Query words found as whole words of the text, so "2" does not match inside a part number. */
        private static double keyword(String query, String text) {
            Set<String> words = new java.util.HashSet<>(List.of(text.toLowerCase(Locale.ROOT).split("\\W+")));
            return Stream.of(query.toLowerCase(Locale.ROOT).split("\\W+")).distinct().filter(words::contains).count();
        }

        /** The evaluate endpoint's matching rules: pages, sections or contains, narrowed by documents. */
        boolean answers(EvaluationRecord.Expect e, ChunkRecord c) {
            String doc = filenames.get(c.documentId()).toLowerCase(Locale.ROOT);
            if (!e.documents().isEmpty() && e.documents().stream().map(d -> d.toLowerCase(Locale.ROOT))
                    .noneMatch(d -> doc.equals(d) || doc.startsWith(d + "."))) {
                return false;
            }
            return e.pages().stream().anyMatch(p -> c.pageLabels().stream().anyMatch(l -> l.equalsIgnoreCase(p)))
                    || e.sections().stream().anyMatch(s -> c.sectionPath().toLowerCase(Locale.ROOT).contains(s.toLowerCase(Locale.ROOT)))
                    || e.contains().stream().anyMatch(s -> c.embedText().toLowerCase(Locale.ROOT).contains(s.toLowerCase(Locale.ROOT)));
        }

        /** Hit rate at n of the evaluation set, with the query embedder the install uses. */
        double hitRate(int n, Function<String, float[]> embed) {
            long hits = evaluation.stream().filter(q -> search(q.question(), embed.apply(q.question()), n).stream()
                    .anyMatch(c -> answers(q.expect(), c))).count();
            return (double) hits / evaluation.size();
        }

        /** Format section 8, step 6: warnings for metrics that fell more than the margin below the baseline. */
        List<String> compare(Function<String, float[]> embed, double margin) {
            List<String> warnings = new ArrayList<>();
            for (Evaluation.Baseline b : manifest.evaluation().baseline()) {
                b.hitRate().forEach((n, expected) -> {
                    double actual = hitRate(n, embed);
                    if (actual < expected - margin) {
                        warnings.add(b.setting() + " hit@" + n + " is " + actual + ", baseline " + expected);
                    }
                });
            }
            return warnings;
        }
    }

    @Test
    void aReleaseFromTheSideloadFolderAnswersQueriesFromThePackageAlone() throws Exception {
        Path inbox = Files.createTempDirectory("inbox");
        Path loaded = Files.createTempDirectory("loaded");
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        TestRelease r = new TestRelease();
        Path written = r.write(inbox);
        // Sign it as GATA-IN would: rewrite with the signer.
        Files.delete(written);
        try (ReleaseWriter w = ReleaseWriter.create(written)) {
            w.writeJson(PackagePaths.PROJECT, r.project);
            w.writeNdjson(PackagePaths.DOCUMENTS, r.documents.stream());
            w.writeNdjson(PackagePaths.SECTIONS, r.sections.stream());
            w.writeNdjson(PackagePaths.CHUNKS, r.chunks.stream());
            w.writeNdjson(PackagePaths.QUESTIONS, r.questions.stream());
            w.writeNdjson(PackagePaths.IMAGES, r.images.stream());
            w.writeNdjson(PackagePaths.CHUNK_IMAGES, r.chunkImages.stream());
            w.writeNdjson(PackagePaths.EVALUATION, r.evaluation.stream());
            w.writeVectors(PackagePaths.CONTENT_VECTORS, 4, r.contentVectors.iterator());
            w.writeVectors(PackagePaths.QUESTION_VECTORS, 4, r.questionVectors.iterator());
            for (Map.Entry<String, byte[]> f : r.files.entrySet()) {
                w.writeFile(f.getKey(), TestRelease.stream(f.getValue()));
            }
            w.finish(r.manifest(w.entries()), SigningTest.signer(pair));
        }
        Files.move(written, inbox.resolve(new ReleaseName("acme-0194f2c3", "manuals-0194f2c3", 14).fileName()));

        // 1. The source offers it; fetching checks the file against the offered hash.
        DirectoryReleaseSource source = new DirectoryReleaseSource(inbox);
        ReleaseRef ref = source.available().getFirst();
        Path file = source.fetch(ref, loaded);

        try (ReleasePackage pkg = ReleasePackage.open(file)) {
            // 2. Signature first, then the package against its manifest (format section 8).
            assertTrue(SigningTest.trusting(pair, true).verify(pkg).signed());
            ReleaseValidator.validate(pkg, new ReleaseValidator.Settings(Set.of(Channel.QA)));

            // 3. Load and query. The "embedder" returns the vector the release stored for the step-2 chunk
            // of the first document, standing in for the install's model after its canary check.
            ReferenceIndex index = new ReferenceIndex(pkg);
            assertEquals(4, index.chunks.size());
            ChunkRecord wanted = r.chunks.get(1);
            float[] query = index.chunks.get(1).vector();
            assertEquals(wanted.id(), index.search("pump procedure step 2 for " + TestRelease.DOC_A, query, 3).getFirst().id());

            // 4. The evaluation set, scored as GATA-CHAT would after loading, against the baseline.
            Function<String, float[]> embed = text -> index.chunks.getFirst().vector();
            assertEquals(1.0, index.hitRate(1, embed), "every chunk carries page 1-1");
            assertEquals(List.of(), index.compare(embed, 0.05), "no metric below the baseline");
        }
    }
}
