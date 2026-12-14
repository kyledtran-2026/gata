package net.peaxy.gata.core.release;

import net.peaxy.gata.core.embedding.Canary;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.search.SearchMode;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Small, valid release records for tests; each test changes what it is about. */
final class ReleaseFixtures {

    static final UUID CUSTOMER = UUID.fromString("0194f2c3-0000-7000-8000-000000000001");
    static final UUID PROJECT = UUID.fromString("0194f2c3-0000-7000-8000-000000000002");
    static final UUID RELEASE = UUID.fromString("0194f2c3-0000-7000-8000-000000000003");
    static final UUID DOCUMENT = UUID.fromString("0194f2c3-0000-7000-8000-000000000004");
    static final UUID CHUNK = UUID.fromString("0194f2c3-0000-7000-8000-000000000005");
    static final String QWEN_QUERY = "Instruct: {instruction}\nQuery:{query}";
    static final String SHA = "a".repeat(64);

    private ReleaseFixtures() {
    }

    static EmbeddingSpec spec() {
        return EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "c54f2e6e80b2d7b7de06f51cec4959f6b3e03418", 4,
                EmbeddingSpec.Pooling.LAST_TOKEN, true, "{text}", "b".repeat(64));
    }

    static List<Canary> canaries() {
        return List.of(
                new Canary(1, Canary.Role.DOCUMENT, "Torque the drain plug to 35 lb-in.", new float[]{0.5f, -0.5f, 0.5f, -0.5f}),
                new Canary(2, Canary.Role.QUERY, "drain plug torque", new float[]{0.1f, 0.2f, 0.3f, 0.92736185f}));
    }

    static SpaceInfo space() {
        return SpaceInfo.of(spec(), QWEN_QUERY, "Given a question, retrieve passages that answer it", canaries(), 0.995);
    }

    static ReleaseManifest.Owner customer() {
        return new ReleaseManifest.Owner(CUSTOMER, "Acme", "acme-0194f2c3");
    }

    static ReleaseManifest.Owner project() {
        return new ReleaseManifest.Owner(PROJECT, "Manuals", "manuals-0194f2c3");
    }

    static Evaluation evaluation() {
        Map<Integer, Double> hits = Map.of(1, 0.62, 3, 0.81, 5, 0.88, 10, 0.93);
        return new Evaluation(120, List.of(new Evaluation.Baseline("HYBRID w0.9 q10", SearchMode.HYBRID, 0.9, 10, 10,
                new TreeMap<>(hits), 0.73, 8)));
    }

    static ReleaseManifest manifest(Channel channel, List<ReleaseManifest.Excluded> excluded) {
        return new ReleaseManifest(ReleaseFormat.RELEASE, ReleaseFormat.VERSION, RELEASE,
                new ReleaseName("acme-0194f2c3", "manuals-0194f2c3", 14), 14, channel, excluded.isEmpty(),
                Instant.parse("2026-12-15T18:04:11Z"), new ReleaseManifest.Producer("gata-intake", "0.0.1-20261215.1"),
                customer(), project(), space(), new ReleaseManifest.Counts(1, 2, 1, 1, 0, 0), excluded, evaluation(),
                ReleaseManifest.FeedbackScale.DEFAULT,
                List.of(new ReleaseManifest.FileEntry(PackagePaths.CHUNKS, 512, SHA),
                        new ReleaseManifest.FileEntry(PackagePaths.CONTENT_VECTORS, 8, SHA)));
    }

    static ReleaseManifest manifest() {
        return manifest(Channel.PRODUCTION, List.of());
    }

    static ChunkRecord chunk(String header, String text) {
        return new ChunkRecord(CHUNK, DOCUMENT, 2, 7, ChunkKind.TEXT, 3, "6-4 GENERAL PROCEDURES", header, text, 42,
                10, 11, List.of("6-11", "6-12"), EmbedText.sha256(header, text));
    }

    static ChunkRecord chunk() {
        return chunk("SG818 Platform Maintenance Manual\nCHAPTER 6 > 6-4", "Torque the drain plug to 35 lb-in.");
    }

    static DocumentRecord document() {
        return new DocumentRecord(DOCUMENT, 2, UUID.randomUUID(), UUID.randomUUID(), "Platform Maintenance Manual",
                null, "manuals/platform", null, "etag-9", Instant.parse("2026-12-01T08:00:00Z"), "application/pdf",
                "SG818-SZ-MMM-030.pdf", 412, true, PackagePaths.source(DOCUMENT, "SG818-SZ-MMM-030.pdf"),
                PackagePaths.source(DOCUMENT, "SG818-SZ-MMM-030.pdf"));
    }
}
