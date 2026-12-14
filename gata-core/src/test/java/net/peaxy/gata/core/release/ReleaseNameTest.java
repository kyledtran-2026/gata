package net.peaxy.gata.core.release;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReleaseNameTest {

    @Test
    void roundTripsThroughText() {
        ReleaseName name = new ReleaseName("acme-1a2b3c4d", "manuals.v2-5e6f7a8b", 14);
        assertEquals("acme-1a2b3c4d/manuals.v2-5e6f7a8b/r14", name.toString());
        assertEquals(name, ReleaseName.parse(name.toString()));
    }

    @Test
    void fileNameJoinsWithDots() {
        assertEquals("acme-1a2b3c4d.manuals-5e6f7a8b.r14.gata.zip",
                new ReleaseName("acme-1a2b3c4d", "manuals-5e6f7a8b", 14).fileName());
    }

    @Test
    void rejectsWhatObjectNamesCannotBe() {
        for (String bad : new String[]{"Acme/manuals/r1", "acme/manuals/1", "acme/manuals/r0", "acme/manuals/r01",
                "acme//r1", "acme/manuals", "-acme/manuals/r1", "acme/man uals/r1", "acme/manuals/r1/"}) {
            assertThrows(IllegalArgumentException.class, () -> ReleaseName.parse(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> new ReleaseName("acme", "manuals", 0));
    }
}
