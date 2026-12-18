package net.peaxy.gata.core.util;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DurationsTest {

    @Test
    void picksAUnitThatFitsTheLength() {
        assertEquals("850 ms", Durations.human(Duration.ofMillis(850)));
        assertEquals("60.0 s", Durations.human(Duration.ofMillis(59_990)));
        assertEquals("48.3 s", Durations.human(Duration.ofMillis(48_300)));
        assertEquals("3 min 05 s", Durations.human(Duration.ofSeconds(185)));
        assertEquals("1 h 02 min", Durations.human(Duration.ofSeconds(3_720)));
    }

    @Test
    void aNegativeDurationIsZero() {
        assertEquals("0 ms", Durations.human(Duration.ofSeconds(-3)));
    }
}
