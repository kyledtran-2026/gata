package net.peaxy.gata.core.release;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import net.peaxy.gata.core.release.feedback.FeedbackManifest;
import net.peaxy.gata.core.release.feedback.FeedbackRecord;
import net.peaxy.gata.core.release.feedback.FeedbackWriter;
import net.peaxy.gata.core.release.feedback.ResultRef;
import net.peaxy.gata.core.release.feedback.RetrievalList;
import net.peaxy.gata.core.release.feedback.SearchSettings;
import net.peaxy.gata.core.search.SearchMode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The JSON Schemas under {@code net/peaxy/gata/core/release/schema/} are the format for readers in
 * other languages; core's records are its reference implementation. This test keeps them in step:
 * every document core writes must pass its schema, and documents core refuses must fail it.
 *
 * <p>The validator (networknt json-schema-validator, with Jackson 2) is a test dependency only, so
 * core's runtime dependencies stay Jackson 3, slf4j and jspecify.
 */
class SchemaConformanceTest {

    static final String SCHEMAS = "/net/peaxy/gata/core/release/schema/";
    static final List<String> NAMES = List.of("manifest", "signature", "project", "document", "section", "chunk",
            "question", "image", "chunk-image", "evaluation", "feedback-manifest", "feedback");

    static final Map<String, String> RELEASE_ENTRIES = Map.ofEntries(
            Map.entry(PackagePaths.MANIFEST, "manifest"), Map.entry(PackagePaths.SIGNATURE, "signature"),
            Map.entry(PackagePaths.PROJECT, "project"), Map.entry(PackagePaths.DOCUMENTS, "document"),
            Map.entry(PackagePaths.SECTIONS, "section"), Map.entry(PackagePaths.CHUNKS, "chunk"),
            Map.entry(PackagePaths.QUESTIONS, "question"), Map.entry(PackagePaths.IMAGES, "image"),
            Map.entry(PackagePaths.CHUNK_IMAGES, "chunk-image"), Map.entry(PackagePaths.EVALUATION, "evaluation"));
    static final Map<String, String> FEEDBACK_ENTRIES = Map.of(PackagePaths.MANIFEST, "feedback-manifest",
            PackagePaths.SIGNATURE, "signature", PackagePaths.FEEDBACK, "feedback");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonSchemaFactory FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    @Test
    void everyDocumentCoreWritesPassesItsSchema() throws Exception {
        Path dir = Files.createTempDirectory("schemas");
        Map<String, JsonNode> samples = new LinkedHashMap<>();
        int checked = check(writeRelease(dir), RELEASE_ENTRIES, samples) + check(writeFeedback(dir), FEEDBACK_ENTRIES, samples);
        assertTrue(checked > 25, "checked " + checked);
        assertEquals(Set.copyOf(NAMES), samples.keySet(), "every schema was exercised");
    }

    @Test
    void documentsCoreRefusesFailTheirSchema() throws Exception {
        Path dir = Files.createTempDirectory("schemas");
        Map<String, JsonNode> s = new LinkedHashMap<>();
        check(writeRelease(dir), RELEASE_ENTRIES, s);
        check(writeFeedback(dir), FEEDBACK_ENTRIES, s);

        assertFails("manifest", with(s.get("manifest"), "complete", true), "complete with exclusions");
        assertFails("manifest", with(s.get("manifest"), "channel", "PRODUCTION"), "PRODUCTION and incomplete");
        ObjectNode unsafe = s.get("manifest").deepCopy();
        ((ObjectNode) unsafe.get("files").get(0)).put("path", "../evil");
        assertFails("manifest", unsafe, "unsafe path");
        assertFails("signature", with(s.get("signature"), "algorithm", "SHA256withRSA"), "another algorithm");
        assertFails("chunk", with(s.get("chunk"), "ordinal", 0), "ordinal 0");
        assertFails("chunk", with(s.get("chunk"), "text", " "), "blank text");
        assertFails("chunk", with(s.get("chunk"), "kind", "POEM"), "unknown kind");
        assertFails("question", with(s.get("question"), "questionNo", 21), "question 21");
        assertFails("image", with(s.get("image"), "file", "files/sources/x.png"), "image outside files/images");
        assertFails("feedback", with(s.get("feedback"), "userRef", "kyle@example.com"), "address as userRef");
        ObjectNode unrated = s.get("feedback").deepCopy();
        unrated.remove("ratedAt");
        assertFails("feedback", unrated, "rating without ratedAt");

        // Within a major version producers may add fields; readers ignore them.
        assertPasses("chunk", with(s.get("chunk"), "addedInVersion1_3", "x"));
    }

    @Test
    void schemasDeclareDraft202012AndTheirId() throws IOException {
        for (String name : NAMES) {
            JsonNode schema = read(name);
            assertEquals("https://json-schema.org/draft/2020-12/schema", schema.get("$schema").asText(), name);
            assertTrue(schema.get("$id").asText().endsWith("/" + name + ".schema.json"), name);
        }
    }

    // ---------------------------------------------------------------- packages

    private static Path writeRelease(Path dir) throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        TestRelease r = new TestRelease();
        r.excluded.add(new ReleaseManifest.Excluded(UUID.randomUUID(), "Draft", ExclusionReason.QUESTIONS_MISSING));
        Path file = dir.resolve("release.gata.zip");
        try (ReleaseWriter w = ReleaseWriter.create(file)) {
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
        return file;
    }

    private static Path writeFeedback(Path dir) throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Instant asked = Instant.parse("2026-12-20T09:15:00Z");
        String space = ReleaseFixtures.space().fingerprint();
        SearchSettings settings = new SearchSettings(SearchMode.HYBRID, 0.9, 10, 20);
        ResultRef result = new ResultRef(UUID.randomUUID(), UUID.randomUUID(), 3, 1, "a".repeat(64), 1, 0.031,
                EnumSet.of(RetrievalList.CONTENT, RetrievalList.QUESTION), true, true);
        List<FeedbackRecord> records = List.of(
                new FeedbackRecord(UUID.randomUUID(), ReleaseFixtures.RELEASE, space, "9".repeat(64), asked,
                        asked.plusSeconds(30), "What is step 1?", settings, "Step 1 is ... [1]", "gemma4-31b", 4,
                        "Good", "u-1", List.of(result)),
                new FeedbackRecord(UUID.randomUUID(), ReleaseFixtures.RELEASE, space, "9".repeat(64), asked, null,
                        "Where is the gage?", settings, null, null, null, null, null, List.of()));
        Path file = dir.resolve("feedback.gata.zip");
        FeedbackWriter.write(file, UUID.randomUUID(), ReleaseFixtures.PROJECT,
                new FeedbackManifest.Producer("gata-chat-onprem", "0.1.0", "site-7"), records, asked,
                SigningTest.signer(pair));
        return file;
    }

    /** Checks every document of the mapped entries; keeps the first of each kind as a sample. */
    private static int check(Path zip, Map<String, String> entries, Map<String, JsonNode> samples) throws IOException {
        int n = 0;
        try (ZipFile z = new ZipFile(zip.toFile())) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                ZipEntry entry = z.getEntry(e.getKey());
                assertNotNull(entry, e.getKey());
                String text;
                try (InputStream in = z.getInputStream(entry)) {
                    text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                List<String> docs = e.getKey().endsWith(".ndjson") ? text.lines().toList() : List.of(text);
                for (String doc : docs) {
                    JsonNode node = JSON.readTree(doc);
                    assertPasses(e.getValue(), node);
                    samples.putIfAbsent(e.getValue(), node);
                    n++;
                }
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- helpers

    private static void assertPasses(String schema, JsonNode doc) throws IOException {
        Set<ValidationMessage> errors = schema(schema).validate(doc);
        assertTrue(errors.isEmpty(), schema + ": " + errors + " in " + doc);
    }

    private static void assertFails(String schema, JsonNode doc, String what) throws IOException {
        assertFalse(schema(schema).validate(doc).isEmpty(), schema + " accepted " + what);
    }

    private static ObjectNode with(JsonNode doc, String field, Object value) {
        ObjectNode copy = doc.deepCopy();
        copy.set(field, JSON.valueToTree(value));
        return copy;
    }

    private static JsonSchema schema(String name) throws IOException {
        try (InputStream in = SchemaConformanceTest.class.getResourceAsStream(SCHEMAS + name + ".schema.json")) {
            assertNotNull(in, "schema " + name);
            return FACTORY.getSchema(in);
        }
    }

    private static JsonNode read(String name) throws IOException {
        try (InputStream in = SchemaConformanceTest.class.getResourceAsStream(SCHEMAS + name + ".schema.json")) {
            assertNotNull(in, "schema " + name);
            return JSON.readTree(in);
        }
    }
}
