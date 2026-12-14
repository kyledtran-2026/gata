package net.peaxy.gata.core.release;

import net.peaxy.gata.core.util.Hashes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseJsonTest {

    @Test
    void manifestRoundTrips() {
        ReleaseManifest m = ReleaseFixtures.manifest(Channel.QA, List.of(new ReleaseManifest.Excluded(
                ReleaseFixtures.DOCUMENT, "Draft", ExclusionReason.QUESTIONS_MISSING)));
        String json = ReleaseJson.write(m);
        assertEquals(m, ReleaseJson.read(PackagePaths.MANIFEST, json, ReleaseManifest.class));
    }

    @Test
    void manifestReadsAsTheFormatDocumentShowsIt() {
        String json = ReleaseJson.write(ReleaseFixtures.manifest());
        assertTrue(json.startsWith("{\"format\":\"gata-release\",\"formatVersion\":\"1.0.0\""), json);
        assertTrue(json.contains("\"name\":\"acme-0194f2c3/manuals-0194f2c3/r14\""), json);
        assertTrue(json.contains("\"createdAt\":\"2026-12-15T18:04:11Z\""), json);
        assertTrue(json.contains("\"hitRate\":{\"1\":0.62,\"3\":0.81,\"5\":0.88,\"10\":0.93}"), json);
        assertTrue(json.contains("\"pooling\":\"LAST_TOKEN\""), json);
        assertFalse(json.contains("canonical"), "derived spec methods are not fields");
    }

    @Test
    void everyRecordRoundTripsOnOneLine() {
        String header = "SG818 Platform Maintenance Manual\nCHAPTER 6 > 6-4";
        List<Object> records = List.of(
                new ProjectRecord(ReleaseFixtures.PROJECT, "Manuals", "manuals-0194f2c3", null,
                        "Given a maintenance question, retrieve the passages that answer it", 10),
                ReleaseFixtures.document(),
                new SectionRecord(ReleaseFixtures.DOCUMENT, 3, 1, "NUMBERED", "6-4", "GENERAL PROCEDURES",
                        "6-4 GENERAL PROCEDURES", "CHAPTER 6 > 6-4 GENERAL PROCEDURES", 2, 7, 9, 7, 14, 10, 13),
                ReleaseFixtures.chunk(header, "Line one.\nLine \"two\".\tTabbed."),
                new QuestionRecord(ReleaseFixtures.CHUNK, 1, "What torque?", Hashes.sha256Hex("What torque?")),
                new ImageRecord(UUID.randomUUID(), ReleaseFixtures.DOCUMENT, 41, PackagePaths.image("c".repeat(64), "png"),
                        "c".repeat(64), "Figure 3-5", "Pressure test", "DIAGRAM", "A gauge on the outlet.", 1240, 880),
                new ChunkImageRecord(ReleaseFixtures.CHUNK, UUID.randomUUID(), ImageVia.CONTAINS, 1),
                new EvaluationRecord("drain-plug-torque", "What torque is applied to the drain plug?", "pdf",
                        new EvaluationRecord.Expect(List.of("6-11"), null, List.of("drain plug"), null)));
        for (Object record : records) {
            String line = ReleaseJson.write(record);
            assertFalse(line.contains("\n"), "one NDJSON line: " + line);
            assertEquals(record, ReleaseJson.read("test", line, record.getClass()));
        }
    }

    @Test
    void absentValuesAreLeftOut() {
        String json = ReleaseJson.write(new ProjectRecord(ReleaseFixtures.PROJECT, "Manuals", "manuals-0194f2c3",
                null, "Find passages", 0));
        assertFalse(json.contains("description"), json);
    }

    @Test
    void unknownFieldsAreIgnored() {
        String json = ReleaseJson.write(ReleaseFixtures.chunk());
        String newer = json.substring(0, json.length() - 1) + ",\"addedInVersion1_3\":{\"x\":1}}";
        assertEquals(ReleaseFixtures.chunk(), ReleaseJson.read("data/chunks.ndjson:1", newer, ChunkRecord.class));
    }

    @Test
    void anExplicitNullNumberIsCorrupt() {
        String json = ReleaseJson.write(ReleaseFixtures.chunk()).replace("\"ordinal\":7", "\"ordinal\":null");
        ReleaseException.Corrupt e = assertThrows(ReleaseException.Corrupt.class,
                () -> ReleaseJson.read("data/chunks.ndjson:1", json, ChunkRecord.class));
        assertEquals("data/chunks.ndjson:1", e.entry());
    }

    @Test
    void aRefusedValueIsCorruptWithTheConstructorsReason() {
        String json = ReleaseJson.write(ReleaseFixtures.chunk()).replace("\"kind\":\"TEXT\"", "\"kind\":\"POEM\"");
        assertThrows(ReleaseException.Corrupt.class, () -> ReleaseJson.read("data/chunks.ndjson:9", json, ChunkRecord.class));

        String badPages = ReleaseJson.write(ReleaseFixtures.chunk()).replace("\"lastPageIdx\":11", "\"lastPageIdx\":2");
        ReleaseException.Corrupt e = assertThrows(ReleaseException.Corrupt.class,
                () -> ReleaseJson.read("data/chunks.ndjson:9", badPages, ChunkRecord.class));
        assertTrue(e.getMessage().startsWith("data/chunks.ndjson:9: "), e.getMessage());
        assertTrue(e.getMessage().contains("before firstPageIdx"), e.getMessage());
    }

    @Test
    void malformedJsonIsCorrupt() {
        assertThrows(ReleaseException.Corrupt.class, () -> ReleaseJson.read("x", "{\"id\":", ChunkRecord.class));
        assertThrows(ReleaseException.Corrupt.class, () -> ReleaseJson.read("x", "null", ChunkRecord.class));
    }
}
