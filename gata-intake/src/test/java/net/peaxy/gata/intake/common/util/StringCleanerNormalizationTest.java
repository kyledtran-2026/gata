package net.peaxy.gata.intake.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The configurable character normalization of {@link StringCleaner}. */
class StringCleanerNormalizationTest {

    private static final TextNormalization ALL = TextNormalization.DEFAULT;

    @Test
    void hyphenLookAlikesBecomeTheAsciiHyphen() {
        assertEquals("MS51957-28", StringCleaner.clean("MS51957‑28", ALL));        // non-breaking hyphen
        assertEquals("STA-TOR", StringCleaner.clean("STA‐TOR", ALL));              // hyphen
        assertEquals("-40 °C", StringCleaner.clean("−40 °C", ALL));                 // minus sign
        assertEquals("555-0100", StringCleaner.clean("555‒0100", ALL));             // figure dash
        assertEquals("AN-960", StringCleaner.clean("AN－960", ALL));                 // fullwidth
    }

    @Test
    void enAndEmDashesAreLeftAsPrinted() {
        assertEquals("95–110 lb-in", StringCleaner.clean("95–110 lb-in", ALL));
        assertEquals("Stop — read first", StringCleaner.clean("Stop — read first", ALL));
    }

    @Test
    void typographicSpacesBecomePlainSpacesAndAreTrimmed() {
        assertEquals("45 in-lb", StringCleaner.clean("45 in-lb", ALL));             // thin space
        assertEquals("Step 1 Remove", StringCleaner.clean("Step 1　Remove ", ALL));
        assertEquals("1 000", StringCleaner.clean("1 000", ALL));                   // figure space
    }

    @Test
    void nfcComposesAccentsAndKeepsSuperscriptsAndFractions() {
        assertEquals("Détente", StringCleaner.clean("Détente", ALL));
        assertEquals("10 Ω", StringCleaner.clean("10 Ω", ALL));               // ohm sign is Ω
        assertEquals("2 m² and ½ in", StringCleaner.clean("2 m² and ½ in", ALL));      // NFKC would change both
        assertEquals("filter", StringCleaner.clean("ﬁlter", ALL));
    }

    @Test
    void eachNormalizationCanBeTurnedOff() {
        String text = "MS51957‑28 Détente";
        assertEquals(text, StringCleaner.clean(text, TextNormalization.NONE));
        assertEquals("MS51957-28 Détente", StringCleaner.clean(text, new TextNormalization(true, false, false)));
        assertEquals("MS51957‑28 Détente", StringCleaner.clean(text, new TextNormalization(false, true, false)));
        assertEquals("MS51957‑28 Détente", StringCleaner.clean(text, new TextNormalization(false, false, true)));
    }

    @Test
    void unchangedTextIsReturnedAsIs() {
        String plain = "Torque the nuts to 95-110 lb-in.";
        assertSame(plain, StringCleaner.normalizeCharacters(plain, ALL));
    }

    @Test
    void theConfiguredSettingIsWhatCleanUses() {
        try {
            StringCleaner.configure(TextNormalization.NONE);
            assertEquals("A‑B", StringCleaner.clean("A‑B"));
            StringCleaner.configure(TextNormalization.DEFAULT);
            assertEquals("A-B", StringCleaner.clean("A‑B"));
        } finally {
            StringCleaner.configure(TextNormalization.DEFAULT);
        }
    }
}
