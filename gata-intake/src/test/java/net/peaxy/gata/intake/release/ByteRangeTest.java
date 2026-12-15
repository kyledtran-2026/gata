package net.peaxy.gata.intake.release;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ByteRangeTest {

    @Test
    void parsesTheRangesAResumingClientSends() {
        assertEquals(new ByteRange(500, 999), ByteRange.parse("bytes=500-", 1000));
        assertEquals(new ByteRange(0, 99), ByteRange.parse("bytes=0-99", 1000));
        assertEquals(new ByteRange(900, 999), ByteRange.parse("bytes=-100", 1000));
        assertEquals(new ByteRange(990, 999), ByteRange.parse("bytes=990-5000", 1000), "clipped");
        assertEquals(new ByteRange(0, 999), ByteRange.parse("bytes=-5000", 1000), "suffix larger than file");
    }

    @Test
    void servesWholeWhatItDoesNotUnderstand() {
        assertEquals(null, ByteRange.parse(null, 1000));
        assertEquals(null, ByteRange.parse("bytes=0-1,5-9", 1000), "several ranges");
        assertEquals(null, ByteRange.parse("items=0-1", 1000));
        assertEquals(null, ByteRange.parse("bytes=-", 1000));
    }

    @Test
    void refusesARangeOutsideTheFile() {
        assertThrows(IllegalArgumentException.class, () -> ByteRange.parse("bytes=1000-", 1000));
        assertThrows(IllegalArgumentException.class, () -> ByteRange.parse("bytes=50-10", 1000));
    }
}
