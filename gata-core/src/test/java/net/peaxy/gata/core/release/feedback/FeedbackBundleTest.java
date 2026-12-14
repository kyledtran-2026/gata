package net.peaxy.gata.core.release.feedback;

import net.peaxy.gata.core.release.ManifestSigner;
import net.peaxy.gata.core.release.ManifestVerifier;
import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseJson;
import net.peaxy.gata.core.release.ReleaseManifest.FeedbackScale;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.release.SignatureAlgorithm;
import net.peaxy.gata.core.release.SigningKeys;
import net.peaxy.gata.core.search.SearchMode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeedbackBundleTest {

    static final UUID PROJECT = UUID.fromString("0194f2c3-0000-7000-8000-000000000002");
    static final UUID OTHER_PROJECT = UUID.fromString("0194f2c3-0000-7000-8000-0000000000ff");
    static final UUID RELEASE_14 = UUID.fromString("0194f2c3-0000-7000-8000-000000000014");
    static final UUID RELEASE_15 = UUID.fromString("0194f2c3-0000-7000-8000-000000000015");
    static final String SPACE = "5".repeat(64);
    static final String QUERY_HASH = "9".repeat(64);
    static final Instant ASKED = Instant.parse("2026-12-20T09:15:00Z");
    static final FeedbackManifest.Producer PRODUCER = new FeedbackManifest.Producer("gata-chat-onprem", "0.1.0", "site-7");

    /** What GATA-IN knows: both releases belong to PROJECT, in one space, with a 1..5 scale. */
    static final FeedbackValidator.ReleaseLookup LOOKUP = id -> id.equals(RELEASE_14) || id.equals(RELEASE_15)
            ? Optional.of(new FeedbackValidator.KnownRelease(PROJECT, SPACE, FeedbackScale.DEFAULT))
            : Optional.empty();

    // ---------------------------------------------------------------- records

    @Test
    void aRatedAnswerWithJudgedResults() {
        FeedbackRecord r = rated(RELEASE_14, 2);
        assertEquals(2, r.results().size());
        assertEquals(EnumSet.of(RetrievalList.CONTENT, RetrievalList.KEYWORD), r.results().getFirst().lists());
        assertEquals(new net.peaxy.gata.core.release.ChunkKey(r.results().getFirst().documentId(), 3, 12),
                r.results().getFirst().key());
    }

    @Test
    void ratedAtGoesWithAnyJudgment() {
        // Asked, never rated: no ratedAt.
        asked(RELEASE_14);
        // A comment alone is a judgment.
        new FeedbackRecord(UUID.randomUUID(), RELEASE_14, SPACE, QUERY_HASH, ASKED, ASKED.plusSeconds(5), "q",
                settings(), "a", "m", null, "Wrong torque value", null, List.of());
        assertThrows(IllegalArgumentException.class, () -> new FeedbackRecord(UUID.randomUUID(), RELEASE_14, SPACE,
                QUERY_HASH, ASKED, null, "q", settings(), "a", "m", 4, null, null, List.of()), "rating without ratedAt");
        assertThrows(IllegalArgumentException.class, () -> new FeedbackRecord(UUID.randomUUID(), RELEASE_14, SPACE,
                QUERY_HASH, ASKED, ASKED, "q", settings(), "a", "m", null, null, null, List.of()), "ratedAt without anything");
        assertThrows(IllegalArgumentException.class, () -> new FeedbackRecord(UUID.randomUUID(), RELEASE_14, SPACE,
                QUERY_HASH, ASKED, ASKED.minusSeconds(1), "q", settings(), "a", "m", 4, null, null, List.of()), "rated before asked");
        assertThrows(IllegalArgumentException.class, () -> new FeedbackRecord(UUID.randomUUID(), RELEASE_14, SPACE,
                QUERY_HASH, ASKED, null, "q", settings(), "a", "m", null, null, null,
                List.of(result(1, null), result(3, null))), "ranks with a gap");
    }

    @Test
    void userRefIsNeverAnAddress() {
        assertThrows(IllegalArgumentException.class, () -> new FeedbackRecord(UUID.randomUUID(), RELEASE_14, SPACE,
                QUERY_HASH, ASKED, null, "q", settings(), null, null, null, null, "kyle@example.com", List.of()));
    }

    @Test
    void resultListsAreWrittenInEnumOrder() {
        ResultRef r = new ResultRef(UUID.randomUUID(), UUID.randomUUID(), 1, 1, "a".repeat(64), 1, 0.03,
                new java.util.LinkedHashSet<>(List.of(RetrievalList.KEYWORD, RetrievalList.CONTENT)), false, null);
        assertTrue(ReleaseJson.write(r).contains("\"lists\":[\"CONTENT\",\"KEYWORD\"]"), ReleaseJson.write(r));
    }

    // ---------------------------------------------------------------- bundles

    @Test
    void aBundleRoundTripsAndValidates() throws IOException {
        Path dir = Files.createTempDirectory("feedback");
        List<FeedbackRecord> records = List.of(rated(RELEASE_14, 5), asked(RELEASE_14), rated(RELEASE_15, 1));
        UUID bundleId = UUID.randomUUID();
        Path file = dir.resolve("feedback." + bundleId + ".gata.zip");
        FeedbackManifest written = FeedbackWriter.write(file, bundleId, PROJECT, PRODUCER, records, ASKED.plusSeconds(3600), null);
        assertEquals(file.getFileName().toString(), written.fileName());
        assertEquals(List.of(RELEASE_14, RELEASE_15), written.releases());
        try (FeedbackBundle bundle = FeedbackBundle.open(file)) {
            assertEquals(written, FeedbackValidator.validate(bundle, LOOKUP));
            try (Stream<FeedbackRecord> read = bundle.records()) {
                assertEquals(records, read.toList());
            }
        }
    }

    @Test
    void aSignedBundleVerifiesWithTheReleaseVerifier() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        ManifestSigner signer = new ManifestSigner(new SigningKeys.KeyPair(pair.getPrivate(), pair.getPublic(),
                SigningKeys.keyId(pair.getPublic()), SignatureAlgorithm.ED25519));
        Path file = Files.createTempDirectory("feedback").resolve("f.gata.zip");
        FeedbackWriter.write(file, UUID.randomUUID(), PROJECT, PRODUCER, List.of(rated(RELEASE_14, 4)), ASKED, signer);
        try (FeedbackBundle bundle = FeedbackBundle.open(file)) {
            ManifestVerifier verifier = new ManifestVerifier(Map.of(signer.keyId(), pair.getPublic()), true);
            assertEquals(signer.keyId(), verifier.verify(bundle).keyId());
        }
    }

    @Test
    void aReleaseGataInDidNotBuildIsRefused() throws IOException {
        UUID unknown = UUID.randomUUID();
        ReleaseException.UnknownRelease e = assertThrows(ReleaseException.UnknownRelease.class,
                () -> validate(List.of(rated(unknown, 3)), PROJECT));
        assertEquals(unknown, e.releaseId());
        assertTrue(e.getMessage().contains("not built by this GATA-IN"), e.getMessage());
    }

    @Test
    void aReleaseOfAnotherProjectIsRefused() throws IOException {
        ReleaseException.UnknownRelease e = assertThrows(ReleaseException.UnknownRelease.class,
                () -> validate(List.of(rated(RELEASE_14, 3)), OTHER_PROJECT));
        assertTrue(e.getMessage().contains("another project"), e.getMessage());
    }

    @Test
    void aRatingOutsideTheReleasesScaleIsCorrupt() throws IOException {
        ReleaseException.Corrupt e = assertThrows(ReleaseException.Corrupt.class,
                () -> validate(List.of(rated(RELEASE_14, 4), rated(RELEASE_14, 7)), PROJECT));
        assertTrue(e.getMessage().startsWith("feedback.ndjson:2: rating 7 is outside"), e.getMessage());
    }

    @Test
    void anotherSpaceThanTheReleasesIsCorrupt() throws IOException {
        FeedbackRecord r = rated(RELEASE_14, 4);
        FeedbackRecord otherSpace = new FeedbackRecord(r.feedbackId(), r.releaseId(), "6".repeat(64), r.queryHash(),
                r.askedAt(), r.ratedAt(), r.query(), r.search(), r.answer(), r.answerModel(), r.rating(), r.comment(),
                r.userRef(), r.results());
        assertThrows(ReleaseException.Corrupt.class, () -> validate(List.of(otherSpace), PROJECT));
    }

    @Test
    void aRepeatedFeedbackIdIsCorrupt() throws IOException {
        FeedbackRecord r = rated(RELEASE_14, 4);
        assertThrows(ReleaseException.Corrupt.class, () -> validate(List.of(r, r), PROJECT));
    }

    @Test
    void aChangedRecordIsCaughtByTheHash() throws IOException {
        Path file = Files.createTempDirectory("feedback").resolve("f.gata.zip");
        FeedbackWriter.write(file, UUID.randomUUID(), PROJECT, PRODUCER, List.of(rated(RELEASE_14, 2)), ASKED, null);
        replace(file, PackagePaths.FEEDBACK, b -> new String(b, StandardCharsets.UTF_8)
                .replace("\"rating\":2", "\"rating\":5").getBytes(StandardCharsets.UTF_8));
        try (FeedbackBundle bundle = FeedbackBundle.open(file)) {
            ReleaseException.Corrupt e = assertThrows(ReleaseException.Corrupt.class,
                    () -> FeedbackValidator.validate(bundle, LOOKUP));
            assertTrue(e.getMessage().contains("SHA-256"), e.getMessage());
        }
    }

    @Test
    void aReleasePackageIsNotAFeedbackBundle() throws IOException {
        Path file = Files.createTempDirectory("feedback").resolve("f.gata.zip");
        FeedbackWriter.write(file, UUID.randomUUID(), PROJECT, PRODUCER, List.of(rated(RELEASE_14, 2)), ASKED, null);
        ReleaseException.Unsupported e = assertThrows(ReleaseException.Unsupported.class, () -> ReleasePackage.open(file));
        assertTrue(e.getMessage().contains("format is gata-feedback"), e.getMessage());
    }

    @Test
    void aManifestMustNameAtLeastOneRelease() {
        assertThrows(IllegalArgumentException.class, () -> new FeedbackManifest("gata-feedback",
                net.peaxy.gata.core.release.ReleaseFormat.VERSION, UUID.randomUUID(), PROJECT, ASKED, PRODUCER,
                List.of(), 0, List.of()));
    }

    // ---------------------------------------------------------------- helpers

    private static FeedbackManifest validate(List<FeedbackRecord> records, UUID project) throws IOException {
        Path file = Files.createTempDirectory("feedback").resolve("f.gata.zip");
        FeedbackWriter.write(file, UUID.randomUUID(), project, PRODUCER, records, ASKED, null);
        try (FeedbackBundle bundle = FeedbackBundle.open(file)) {
            return FeedbackValidator.validate(bundle, LOOKUP);
        }
    }

    static SearchSettings settings() {
        return new SearchSettings(SearchMode.HYBRID, 0.9, 10, 20);
    }

    static ResultRef result(int rank, Boolean relevant) {
        return new ResultRef(UUID.randomUUID(), UUID.randomUUID(), 3, 10 + 2 * rank, "a".repeat(64), rank,
                0.05 / rank, EnumSet.of(RetrievalList.CONTENT, RetrievalList.KEYWORD), rank == 1, relevant);
    }

    static FeedbackRecord rated(UUID release, int rating) {
        return new FeedbackRecord(UUID.randomUUID(), release, SPACE, QUERY_HASH, ASKED, ASKED.plusSeconds(40),
                "What torque is applied to the drain plug?", settings(), "Torque the drain plug to 35 lb-in [1].",
                "gemma4-31b", rating, rating <= 2 ? "Cited the wrong table" : null, "u-3f9a",
                List.of(result(1, true), result(2, false)));
    }

    static FeedbackRecord asked(UUID release) {
        return new FeedbackRecord(UUID.randomUUID(), release, SPACE, QUERY_HASH, ASKED, null, "Where is the sight gage?",
                settings(), "On the reservoir [1].", "gemma4-31b", null, null, null, List.of(result(1, null)));
    }

    private static void replace(Path zip, String name, java.util.function.UnaryOperator<byte[]> change) throws IOException {
        Path copy = zip.resolveSibling("copy.zip");
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip));
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(copy))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                byte[] bytes = in.readAllBytes();
                out.putNextEntry(new ZipEntry(e.getName()));
                out.write(e.getName().equals(name) ? change.apply(bytes) : bytes);
                out.closeEntry();
            }
        }
        Files.move(copy, zip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
