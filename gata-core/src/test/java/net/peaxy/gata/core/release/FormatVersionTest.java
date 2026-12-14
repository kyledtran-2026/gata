package net.peaxy.gata.core.release;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormatVersionTest {

    @Test
    void parsesAndPrints() {
        FormatVersion v = FormatVersion.parse("1.12.3");
        assertEquals(new FormatVersion(1, 12, 3), v);
        assertEquals("1.12.3", v.toString());
    }

    @Test
    void readsEveryVersionOfItsOwnMajorOnly() {
        FormatVersion reader = new FormatVersion(1, 0, 0);
        assertTrue(reader.canRead(FormatVersion.parse("1.4.0")), "a newer minor only adds fields");
        assertTrue(reader.canRead(FormatVersion.parse("1.0.0")));
        assertFalse(reader.canRead(FormatVersion.parse("2.0.0")));
        assertFalse(reader.canRead(FormatVersion.parse("0.9.0")));
    }

    @Test
    void ordersNumericallyNotAsText() {
        assertTrue(FormatVersion.parse("1.10.0").compareTo(FormatVersion.parse("1.9.0")) > 0);
    }

    @Test
    void rejectsOtherForms() {
        for (String bad : new String[]{"1.0", "1.0.0.0", "01.0.0", "-1.0.0", "v1.0.0", "1.0.0-rc1", "", " 1.0.0"}) {
            assertThrows(IllegalArgumentException.class, () -> FormatVersion.parse(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> FormatVersion.parse(null));
    }
}
