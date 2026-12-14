package net.peaxy.gata.core.release;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackagePathsTest {

    private static final UUID DOC = UUID.fromString("0194f2c3-0000-7000-8000-000000000004");

    @Test
    void acceptsOrdinaryPaths() {
        assertEquals("data/chunks.ndjson", PackagePaths.requireSafe("data/chunks.ndjson"));
        assertEquals("files/sources/x/Wartung Übersicht (2).pdf",
                PackagePaths.requireSafe("files/sources/x/Wartung Übersicht (2).pdf"));
    }

    @Test
    void rejectsPathsThatLeaveTheTargetDirectory() {
        for (String bad : new String[]{"../evil", "data/../../evil", "/etc/passwd", "data//x", "data/./x", "data/",
                "data\\x", "C:x", "c:/x", "data/x\u0000.pdf", "data/\nx", ""}) {
            assertThrows(IllegalArgumentException.class, () -> PackagePaths.requireSafe(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> PackagePaths.requireSafe("a/".repeat(300)));
    }

    @Test
    void sourceFileNamesAreMadeSafeAndKeepTheirExtension() {
        assertEquals("evil.pdf", PackagePaths.safeFileName("..\\..\\evil.pdf"));
        assertEquals("evil.pdf", PackagePaths.safeFileName("../../evil.pdf"));
        assertEquals("a_b_.docx", PackagePaths.safeFileName("a:b?.docx"));
        assertEquals("_CON.pdf", PackagePaths.safeFileName("CON.pdf"));
        assertEquals("_lpt1", PackagePaths.safeFileName("lpt1"));
        assertEquals("CONTROL.pdf", PackagePaths.safeFileName("CONTROL.pdf"));
        assertEquals("notes", PackagePaths.safeFileName(" .notes. "));
        assertEquals("source", PackagePaths.safeFileName("..."));
        assertEquals("source", PackagePaths.safeFileName(null));
        assertEquals("Wartung Übersicht.pdf", PackagePaths.safeFileName("Wartung Übersicht.pdf"));
        assertEquals("tab_name.txt", PackagePaths.safeFileName("tab\tname.txt"));

        String longName = PackagePaths.safeFileName("x".repeat(300) + ".pdf");
        assertEquals(PackagePaths.MAX_FILE_NAME, longName.length());
        assertTrue(longName.endsWith("x.pdf"));
    }

    @Test
    void doesNotSplitASurrogatePairWhenShortening() {
        String name = PackagePaths.safeFileName("a".repeat(195) + "😀😀😀😀.pdf");
        assertFalse(Character.isHighSurrogate(name.charAt(name.length() - 5)));
        assertTrue(name.length() <= PackagePaths.MAX_FILE_NAME);
    }

    @Test
    void buildsEntryPaths() {
        assertEquals("files/sources/" + DOC + "/manual.pdf", PackagePaths.source(DOC, "C:\\docs\\manual.pdf"));
        assertEquals("files/converted/" + DOC + ".pdf", PackagePaths.converted(DOC));
        assertEquals("files/images/" + "c".repeat(64) + ".jpg", PackagePaths.image("c".repeat(64), "JPG"));
        assertThrows(IllegalArgumentException.class, () -> PackagePaths.image("c".repeat(64), "j/pg"));
        assertThrows(IllegalArgumentException.class, () -> PackagePaths.image("C".repeat(64), "jpg"));
    }

    @Test
    void storesWhatDoesNotCompress() {
        assertTrue(PackagePaths.isStored(PackagePaths.CONTENT_VECTORS));
        assertTrue(PackagePaths.isStored(PackagePaths.converted(DOC)));
        assertFalse(PackagePaths.isStored(PackagePaths.CHUNKS));
        assertFalse(PackagePaths.isStored(PackagePaths.MANIFEST));
    }
}
