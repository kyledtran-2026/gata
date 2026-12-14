package net.peaxy.gata.core.release;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleasePackageTest {

    // ---------------------------------------------------------------- round trip

    @Test
    void aWrittenReleaseReadsBackAndValidates() throws IOException {
        inTempDir(dir -> {
            TestRelease r = new TestRelease();
            Path file = r.write(dir);
            try (ReleasePackage pkg = ReleasePackage.open(file)) {
                ReleaseManifest m = ReleaseValidator.validate(pkg, ReleaseValidator.Settings.acceptAll());
                assertEquals(r.manifest(m.files()), m);
                assertEquals(r.project, pkg.project());
                try (Stream<ChunkRecord> chunks = pkg.chunks()) {
                    assertEquals(r.chunks, chunks.toList());
                }
                try (Stream<QuestionRecord> questions = pkg.questions()) {
                    assertEquals(r.questions, questions.toList());
                }
                try (Stream<float[]> vectors = pkg.vectors(PackagePaths.CONTENT_VECTORS)) {
                    List<float[]> read = vectors.toList();
                    assertEquals(r.contentVectors.size(), read.size());
                    for (int i = 0; i < read.size(); i++) {
                        assertArrayEquals(VectorCodec.decode(VectorCodec.encode(r.contentVectors.get(i)), 4), read.get(i));
                    }
                }
                assertTrue(pkg.signature().isEmpty());
                assertArrayEquals(TestRelease.PDF, pkg.open(r.documents.get(0).sourceFile()).readAllBytes());
            }
        });
    }

    @Test
    void sameContentGivesTheSameBytes() throws IOException {
        inTempDir(dir -> {
            TestRelease r = new TestRelease();
            Path a = Files.createDirectories(dir.resolve("a"));
            Path b = Files.createDirectories(dir.resolve("b"));
            assertArrayEquals(Files.readAllBytes(r.write(a)), Files.readAllBytes(r.write(b)));
        });
    }

    @Test
    void extractsEntriesUnderTheTargetFolder() throws IOException {
        inTempDir(dir -> {
            Path file = new TestRelease().write(dir);
            try (ReleasePackage pkg = ReleasePackage.open(file)) {
                Path out = pkg.extract(PackagePaths.CONTENT_VECTORS, dir.resolve("loaded"));
                assertEquals(dir.resolve("loaded/vectors/content.f16").toAbsolutePath().normalize(), out);
                try (VectorCodec.VectorFile vf = new VectorCodec.VectorFile(out, 4)) {
                    assertEquals(4, vf.count());
                }
            }
        });
    }

    // ---------------------------------------------------------------- writer guards

    @Test
    void writerRefusesAManifestThatDoesNotListItsEntries() throws IOException {
        inTempDir(dir -> {
            TestRelease r = new TestRelease();
            try (ReleaseWriter w = ReleaseWriter.create(dir.resolve("x.zip"))) {
                w.writeJson(PackagePaths.PROJECT, r.project);
                List<ReleaseManifest.FileEntry> wrong = List.of(new ReleaseManifest.FileEntry(PackagePaths.PROJECT, 1,
                        ReleaseFixtures.SHA));
                assertThrows(IllegalArgumentException.class, () -> w.writeManifest(r.manifest(wrong)));
                assertThrows(IllegalArgumentException.class, () -> w.writeJson(PackagePaths.PROJECT, r.project), "twice");
                assertThrows(IllegalArgumentException.class, () -> w.writeJson(PackagePaths.MANIFEST, r.project));
                assertThrows(IllegalArgumentException.class, () -> w.writeJson("../x.json", r.project));
                w.writeManifest(r.manifest(w.entries()));
                assertThrows(IllegalStateException.class, () -> w.writeJson(PackagePaths.DOCUMENTS, r.project), "after manifest");
            }
            assertThrows(IOException.class, () -> ReleaseWriter.create(dir.resolve("x.zip")).close(), "no overwrite");
        });
    }

    // ---------------------------------------------------------------- opening

    @Test
    void notAZipIsCorrupt() throws IOException {
        inTempDir(dir -> {
            Path file = dir.resolve("x.gata.zip");
            TestRelease.writeBytes(file, "not a zip".getBytes(StandardCharsets.UTF_8));
            assertThrows(ReleaseException.Corrupt.class, () -> ReleasePackage.open(file));
        });
    }

    @Test
    void anUnsafeEntryNameIsRefusedOnOpen() throws IOException {
        corrupt(r -> {
        }, file -> TestRelease.rewrite(file, Map.of(), Map.of("../../evil.sh", new byte[]{1}), Set.of()),
                ReleaseException.Corrupt.class, "segment");
    }

    @Test
    void aMissingManifestIsCorrupt() throws IOException {
        corrupt(r -> {
        }, file -> TestRelease.rewrite(file, Map.of(), Map.of(), Set.of(PackagePaths.MANIFEST)),
                ReleaseException.Corrupt.class, "manifest.json: missing");
    }

    @Test
    void aNewerMajorVersionIsUnsupportedNotCorrupt() throws IOException {
        corrupt(r -> r.formatVersion = new FormatVersion(2, 0, 0), file -> {
        }, ReleaseException.Unsupported.class, "major version 2");
    }

    @Test
    void aNewerMinorVersionIsRead() throws IOException {
        inTempDir(dir -> {
            TestRelease r = new TestRelease();
            r.formatVersion = new FormatVersion(1, 3, 0);
            try (ReleasePackage pkg = ReleasePackage.open(r.write(dir))) {
                ReleaseValidator.validate(pkg, ReleaseValidator.Settings.acceptAll());
            }
        });
    }

    @Test
    void anotherFormatIsUnsupported() throws IOException {
        corrupt(r -> {
        }, file -> TestRelease.rewrite(file, Map.of(PackagePaths.MANIFEST, b -> new String(b, StandardCharsets.UTF_8)
                        .replace("\"gata-release\"", "\"gata-feedback\"").getBytes(StandardCharsets.UTF_8)), Map.of(), Set.of()),
                ReleaseException.Unsupported.class, "format is gata-feedback");
    }

    // ---------------------------------------------------------------- channel and entries

    @Test
    void aChannelTheInstallDoesNotAcceptIsRefused() throws IOException {
        inTempDir(dir -> {
            Path file = new TestRelease().write(dir);
            try (ReleasePackage pkg = ReleasePackage.open(file)) {
                ReleaseException.ChannelRefused e = assertThrows(ReleaseException.ChannelRefused.class,
                        () -> ReleaseValidator.validate(pkg, new ReleaseValidator.Settings(EnumSet.of(Channel.PRODUCTION))));
                assertEquals(Channel.QA, e.channel());
            }
        });
    }

    @Test
    void aChangedByteIsCaughtByTheHash() throws IOException {
        corrupt(r -> {
        }, file -> TestRelease.rewrite(file, Map.of(PackagePaths.CHUNKS, ReleasePackageTest::flipLastLetter), Map.of(),
                Set.of()), ReleaseException.Corrupt.class, "data/chunks.ndjson: SHA-256");
    }

    @Test
    void anEntryNotInTheManifestIsCorrupt() throws IOException {
        corrupt(r -> {
        }, file -> TestRelease.rewrite(file, Map.of(), Map.of("files/extra.bin", new byte[]{1}), Set.of()),
                ReleaseException.Corrupt.class, "not listed in the manifest");
    }

    @Test
    void aListedEntryThatIsMissingIsCorrupt() throws IOException {
        corrupt(r -> {
        }, file -> TestRelease.rewrite(file, Map.of(), Map.of(), Set.of(PackagePaths.QUESTION_VECTORS)),
                ReleaseException.Corrupt.class, "missing from the package");
    }

    @Test
    void aRequiredEntryCannotBeLeftOut() throws IOException {
        inTempDir(dir -> {
            TestRelease r = new TestRelease();
            Path file = dir.resolve("x.gata.zip");
            try (ReleaseWriter w = ReleaseWriter.create(file)) {
                w.writeJson(PackagePaths.PROJECT, r.project);
                r.evaluation.clear();
                w.writeManifest(r.manifest(w.entries()));
            }
            assertValidationFails(file, ReleaseException.Corrupt.class, "every release has this entry");
        });
    }

    // ---------------------------------------------------------------- records

    @Test
    void countsMustMatchTheRecords() throws IOException {
        corrupt(r -> r.counts = c -> new ReleaseManifest.Counts(c.documents(), c.sections(), c.chunks(), c.questions() + 1,
                        c.images(), c.chunkImages()), file -> {
                }, ReleaseException.Corrupt.class, "data/questions.ndjson: 8 records; the manifest counts 9");
    }

    @Test
    void ordinalsHaveNoGaps() throws IOException {
        corrupt(r -> {
            ChunkRecord c = r.chunks.remove(0);
            r.contentVectors.remove(0);
            r.questions.removeIf(q -> q.chunkId().equals(c.id()));
            r.questionVectors.subList(0, 2).clear();
            r.chunkImages.clear();
        }, file -> {
        }, ReleaseException.Corrupt.class, "data/chunks.ndjson:1: ordinal 2; expected 1");
    }

    @Test
    void aChunkOfAnotherDocumentVersionIsCorrupt() throws IOException {
        corrupt(r -> {
            ChunkRecord c = r.chunks.get(0);
            r.chunks.set(0, new ChunkRecord(c.id(), c.documentId(), 2, c.ordinal(), c.kind(), c.sectionNo(), c.sectionPath(),
                    c.header(), c.text(), c.tokenCount(), c.firstPageIdx(), c.lastPageIdx(), c.pageLabels(), c.embedSha256()));
        }, file -> {
        }, ReleaseException.Corrupt.class, "version 2; the release has version 3");
    }

    @Test
    void aChunkWhoseHashIsNotItsTextIsCorrupt() throws IOException {
        corrupt(r -> {
            ChunkRecord c = r.chunks.get(1);
            r.chunks.set(1, new ChunkRecord(c.id(), c.documentId(), c.documentVersion(), c.ordinal(), c.kind(),
                    c.sectionNo(), c.sectionPath(), c.header(), c.text() + " edited", c.tokenCount(), c.firstPageIdx(),
                    c.lastPageIdx(), c.pageLabels(), c.embedSha256()));
        }, file -> {
        }, ReleaseException.Corrupt.class, "data/chunks.ndjson:2: embedSha256");
    }

    @Test
    void documentsMustNotBeInterleaved() throws IOException {
        corrupt(r -> {
            // A1, B1, A2, B2: every ordinal is right, but the documents are mixed.
            List<ChunkRecord> c = r.chunks;
            r.chunks = List.of(c.get(0), c.get(2), c.get(1), c.get(3));
            List<float[]> v = r.contentVectors;
            r.contentVectors = List.of(v.get(0), v.get(2), v.get(1), v.get(3));
            r.questions.clear();
            r.questionVectors.clear();
        }, file -> {
        }, ReleaseException.Corrupt.class, "are not together");
    }

    @Test
    void aQuestionOfAnUnknownChunkIsCorrupt() throws IOException {
        corrupt(r -> {
            QuestionRecord q = r.questions.get(0);
            r.questions.set(0, new QuestionRecord(java.util.UUID.randomUUID(), q.questionNo(), q.text(), q.questionSha256()));
        }, file -> {
        }, ReleaseException.Corrupt.class, "data/questions.ndjson:1: chunk");
    }

    @Test
    void questionsBeyondTheProjectsCountAreCorrupt() throws IOException {
        corrupt(r -> {
            ProjectRecord p = r.project;
            r.project = new ProjectRecord(p.id(), p.name(), p.objectName(), p.description(), p.queryInstruction(), 1);
        }, file -> {
        }, ReleaseException.Corrupt.class, "exceeds the project's questionsPerChunk 1");
    }

    @Test
    void aLinkToAnUnknownImageIsCorrupt() throws IOException {
        corrupt(r -> {
            ChunkImageRecord l = r.chunkImages.get(0);
            r.chunkImages.set(0, new ChunkImageRecord(l.chunkId(), java.util.UUID.randomUUID(), l.via(), 1));
        }, file -> {
        }, ReleaseException.Corrupt.class, "is not in images.ndjson");
    }

    @Test
    void anImageRecordMustNameItsFilesHash() throws IOException {
        corrupt(r -> {
            ImageRecord i = r.images.get(0);
            r.images.set(0, new ImageRecord(i.id(), i.documentId(), i.pageIdx(), i.file(), "d".repeat(64), i.caption(),
                    i.title(), i.kind(), i.description(), i.width(), i.height()));
        }, file -> {
        }, ReleaseException.Corrupt.class, "sha256 differs");
    }

    @Test
    void aSourceFileThatIsNotInThePackageIsCorrupt() throws IOException {
        corrupt(r -> r.files.remove(PackagePaths.source(TestRelease.DOC_A, "TM-1234.pdf")), file -> {
        }, ReleaseException.Corrupt.class, "sourceFile");
    }

    @Test
    void anAttachmentsParentMustBeReleasedOrExcluded() throws IOException {
        corrupt(r -> {
            r.documents.remove(0);
            r.sections.subList(0, 2).clear();
            r.chunks.subList(0, 2).clear();
            r.contentVectors.subList(0, 2).clear();
            r.questions.subList(0, 4).clear();
            r.questionVectors.subList(0, 4).clear();
            r.images.clear();
            r.chunkImages.clear();
            r.files.clear();
        }, file -> {
        }, ReleaseException.Corrupt.class, "neither released nor excluded");
    }

    @Test
    void anExcludedParentIsFine() throws IOException {
        inTempDir(dir -> {
            TestRelease r = new TestRelease();
            r.documents.remove(0);
            r.sections.subList(0, 2).clear();
            r.chunks.subList(0, 2).clear();
            r.contentVectors.subList(0, 2).clear();
            r.questions.subList(0, 4).clear();
            r.questionVectors.subList(0, 4).clear();
            r.images.clear();
            r.chunkImages.clear();
            r.files.clear();
            r.excluded.add(new ReleaseManifest.Excluded(TestRelease.DOC_A, "TM-1234", ExclusionReason.NOT_EMBEDDED));
            try (ReleasePackage pkg = ReleasePackage.open(r.write(dir))) {
                assertTrue(!ReleaseValidator.validate(pkg, ReleaseValidator.Settings.acceptAll()).complete());
            }
        });
    }

    @Test
    void vectorsMustMatchTheirRecordCount() throws IOException {
        corrupt(r -> r.questionVectors.remove(0), file -> {
        }, ReleaseException.Corrupt.class, "vectors/questions.f16: 56 bytes; 8 vectors");
    }

    @Test
    void aVectorOfTheWrongLengthInANormalizedSpaceIsCorrupt() throws IOException {
        corrupt(r -> r.contentVectors.set(2, new float[]{1, 1, 0, 0}), file -> {
        }, ReleaseException.Corrupt.class, "vector 2 has length");
    }

    @Test
    void aBadRecordNamesItsLine() throws IOException {
        corrupt(r -> {
        }, file -> {
            // Rewrite sections with a broken third line and a manifest that lists the new hash, as a buggy producer would.
            byte[] broken = new String(TestRelease.readEntry(file, PackagePaths.SECTIONS), StandardCharsets.UTF_8)
                    .replaceFirst("(?s)^((?:[^\\n]*\\n){2})[^\\n]*", "$1{\"documentId\":\"x\"}")
                    .getBytes(StandardCharsets.UTF_8);
            relist(file, PackagePaths.SECTIONS, broken);
        }, ReleaseException.Corrupt.class, "data/sections.ndjson:3:");
    }

    // ---------------------------------------------------------------- helpers

    @FunctionalInterface
    interface IoConsumer<T> {
        void accept(T t) throws IOException;
    }

    private static void corrupt(Consumer<TestRelease> change, IoConsumer<Path> damage,
                                Class<? extends ReleaseException> expected, String message) throws IOException {
        inTempDir(dir -> {
            TestRelease r = new TestRelease();
            change.accept(r);
            Path file = r.write(dir);
            damage.accept(file);
            assertValidationFails(file, expected, message);
        });
    }

    private static void assertValidationFails(Path file, Class<? extends ReleaseException> expected, String message) {
        ReleaseException e = assertThrows(expected, () -> {
            try (ReleasePackage pkg = ReleasePackage.open(file)) {
                ReleaseValidator.validate(pkg, ReleaseValidator.Settings.acceptAll());
            }
        });
        assertTrue(e.getMessage().contains(message), "message was: " + e.getMessage());
    }

    /** Replaces an entry and updates its line in the manifest, so only the record checks can catch it. */
    private static void relist(Path file, String path, byte[] bytes) throws IOException {
        ReleaseManifest m = ReleaseJson.read("m", TestRelease.readEntry(file, PackagePaths.MANIFEST), ReleaseManifest.class);
        List<ReleaseManifest.FileEntry> files = m.files().stream().map(f -> f.path().equals(path)
                ? new ReleaseManifest.FileEntry(path, bytes.length, net.peaxy.gata.core.util.Hashes.sha256Hex(bytes)) : f).toList();
        ReleaseManifest relisted = new ReleaseManifest(m.format(), m.formatVersion(), m.releaseId(), m.name(), m.sequence(),
                m.channel(), m.complete(), m.createdAt(), m.producer(), m.customer(), m.project(), m.embeddingSpace(),
                m.counts(), m.excluded(), m.evaluation(), m.feedback(), files);
        Map<String, Function<byte[], byte[]>> change = Map.of(path, b -> bytes,
                PackagePaths.MANIFEST, b -> ReleaseJson.writeBytes(relisted));
        TestRelease.rewrite(file, change, Map.of(), Set.of());
    }

    private static byte[] flipLastLetter(byte[] b) {
        byte[] c = Arrays.copyOf(b, b.length);
        for (int i = c.length - 1; i >= 0; i--) {
            if (c[i] >= 'a' && c[i] <= 'z') {
                c[i] = (byte) (c[i] == 'a' ? 'b' : 'a');
                return c;
            }
        }
        throw new IllegalStateException();
    }

    private static void inTempDir(IoConsumer<Path> body) throws IOException {
        Path dir = Files.createTempDirectory("release-test");
        try {
            body.accept(dir);
        } finally {
            try (Stream<Path> all = Files.walk(dir)) {
                all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
