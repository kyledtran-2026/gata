package net.peaxy.gata.intake.source.objectstore;

import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.model.SourceContent;
import net.peaxy.gata.intake.objectstore.InMemoryObjectStoreService;
import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.source.SourceConfig;
import net.peaxy.gata.intake.source.SourceException;
import net.peaxy.gata.intake.source.SourceRef;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObjectStoreConnectorTest {

    private static final String BASE = "acme-0193abcd/manuals-0193ef01/";
    private static final ProjectRef PROJECT =
            new ProjectRef(UUID.randomUUID(), UUID.randomUUID(), "acme-0193abcd", "manuals-0193ef01");

    private final InMemoryObjectStoreService store = new InMemoryObjectStoreService("gata-inbox", true);
    private final ObjectStoreConnector connector = new ObjectStoreConnector(new InboxStore(store));

    private void put(String key, String text) {
        store.putBytes(key, text.getBytes(StandardCharsets.UTF_8), "application/octet-stream");
    }

    private static SourceConfig config(Object prefix, Object include, Object exclude) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (prefix != null) {
            values.put("prefix", prefix);
        }
        if (include != null) {
            values.put("include", include);
        }
        if (exclude != null) {
            values.put("exclude", exclude);
        }
        return new SourceConfig(UUID.randomUUID(), PROJECT, values, null);
    }

    private List<String> ids(SourceConfig config) {
        return connector.list(config).map(SourceRef::externalId).toList();
    }

    @Test
    void listsTheProjectsFolderOnlyWithRelativeIds() {
        put(BASE + "b.pdf", "b");
        put(BASE + "Vol 1/a.pdf", "aa");
        put(BASE + "Vol 1/", "");                        // folder marker
        put(BASE + ".hidden/x.pdf", "x");
        put(BASE + "Vol 1/~$a.docx", "lock");
        put("acme-0193abcd/other-0193ffff/c.pdf", "c");  // another project
        put("globex-01930000/manuals-0193ef01/d.pdf", "d");

        List<SourceRef> refs = connector.list(config(null, null, null)).toList();

        assertEquals(List.of("Vol 1/a.pdf", "b.pdf"), refs.stream().map(SourceRef::externalId).toList());
        SourceRef a = refs.getFirst();
        assertEquals("a.pdf", a.title());
        assertEquals("pdf", a.ext());
        assertEquals("Vol 1", a.path());
        assertNull(a.link());
        assertNull(refs.get(1).path());
    }

    @Test
    void aPrefixSelectsASubfolderOfTheProject() {
        put(BASE + "manuals/a.pdf", "a");
        put(BASE + "manuals/sub/b.pdf", "b");
        put(BASE + "notes/c.md", "c");

        assertEquals(List.of("a.pdf", "sub/b.pdf"), ids(config("manuals", null, null)));
        assertEquals(List.of("a.pdf", "sub/b.pdf"), ids(config("/manuals/", null, null)));
        assertEquals("s3://gata-inbox/" + BASE + "manuals/", connector.location(config("manuals", null, null)));
        assertEquals("s3://gata-inbox/" + BASE, connector.location(config(null, null, null)));
    }

    @Test
    void aPrefixCannotLeaveTheProjectsFolder() {
        for (String bad : List.of("../other-0193ffff", "manuals/../..", "a//b", "./a")) {
            assertThrows(SourceException.Misconfigured.class, () -> connector.validate(config(bad, null, null)), bad);
        }
    }

    @Test
    void includeAndExcludeMatchTheKeyBelowTheSourcesFolder() {
        put(BASE + "top.pdf", "x");
        put(BASE + "a/deep.pdf", "x");
        put(BASE + "a/skip.docx", "x");
        put(BASE + "drafts/draft.pdf", "x");

        assertEquals(List.of("a/deep.pdf", "top.pdf"), ids(config(null, List.of("**.pdf"), "drafts/**")));
        assertEquals(List.of("top.pdf"), ids(config(null, "*.pdf", null)));
    }

    @Test
    void theTokenChangesWhenTheObjectChanges() throws InterruptedException {
        put(BASE + "x.txt", "one");
        String before = connector.list(config(null, null, null)).toList().getFirst().versionToken();
        Thread.sleep(5);
        put(BASE + "x.txt", "two");
        String after = connector.list(config(null, null, null)).toList().getFirst().versionToken();
        assertNotEquals(before, after);
    }

    @Test
    void theTokenUsesTheETagWithoutItsQuotes() {
        ObjectInfo info = new ObjectInfo("k", 42, "\"9b2cf535f27731c974343645a3985328\"", Instant.EPOCH);
        assertEquals("9b2cf535f27731c974343645a3985328-42", ObjectStoreConnector.token(info));
        assertEquals("42-0", ObjectStoreConnector.token(new ObjectInfo("k", 42, null, Instant.EPOCH)));
    }

    @Test
    void fetchReadsTheObjectAndReportsAMissingOne() throws IOException {
        put(BASE + "manuals/a.txt", "hello");
        SourceConfig cfg = config("manuals", null, null);
        SourceRef ref = connector.list(cfg).toList().getFirst();

        SourceContent content = connector.fetch(cfg, ref);
        assertEquals(5, content.size());
        try (InputStream in = content.content().open()) {
            assertEquals("hello", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertEquals(BASE + "manuals/a.txt", content.metadata().get("key"));
        assertEquals("gata-inbox", content.metadata().get("bucket"));

        store.delete(BASE + "manuals/a.txt");
        assertThrows(SourceException.FetchFailed.class, () -> connector.fetch(cfg, ref));
    }

    @Test
    void aMissingInboxBucketIsAMisconfiguration() {
        ObjectStoreConnector noBucket = new ObjectStoreConnector(new InboxStore(new InMemoryObjectStoreService("gata-inbox", false)));
        SourceException.Misconfigured e = assertThrows(SourceException.Misconfigured.class,
                () -> noBucket.validate(config(null, null, null)));
        assertTrue(e.getMessage().contains("gata-inbox"), e.getMessage());
    }
}
