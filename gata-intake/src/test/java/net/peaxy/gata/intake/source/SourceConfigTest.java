package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceConfigTest {

    private static SourceConfig config(Map<String, Object> values, String secret) {
        ProjectRef project = new ProjectRef(UUID.randomUUID(), UUID.randomUUID(), "acme-0193abcd", "manuals-0193ef01");
        return new SourceConfig(null, project, values, secret);
    }

    @Test
    void readsStringsAndListsOfStrings() {
        SourceConfig c = config(Map.of("root", "/data", "include", List.of("**.pdf", "**.docx"), "exclude", "drafts/**"), null);
        assertEquals("/data", c.requiredString("root"));
        assertEquals(List.of("**.pdf", "**.docx"), c.strings("include"));
        assertEquals(List.of("drafts/**"), c.strings("exclude"));
        assertEquals(List.of(), c.strings("absent"));
    }

    @Test
    void aWrongShapeIsAMisconfigurationNamingTheSetting() {
        SourceConfig c = config(Map.of("root", 42, "include", List.of("ok", 7)), null);
        SourceException.Misconfigured root = assertThrows(SourceException.Misconfigured.class, () -> c.string("root"));
        assertTrue(root.getMessage().contains("config.root"), root.getMessage());
        assertThrows(SourceException.Misconfigured.class, () -> c.strings("include"));
        assertThrows(SourceException.Misconfigured.class, () -> c.requiredString("missing"));
    }

    @Test
    void neverPrintsTheSecret() {
        SourceConfig c = config(Map.of(), "s3cr3t-token");
        assertFalse(c.toString().contains("s3cr3t-token"), c.toString());
        assertEquals("s3cr3t-token", c.requiredSecret());
        assertThrows(SourceException.Misconfigured.class, () -> config(Map.of(), null).requiredSecret());
    }
}
