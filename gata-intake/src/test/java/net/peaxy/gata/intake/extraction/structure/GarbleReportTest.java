package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.spelling.SpellingProperties;
import net.peaxy.gata.intake.extraction.spelling.SpellingVocabulary;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The garbled-text report over a section tree, with the real dictionary and a fixed suggester. */
class GarbleReportTest {

    private static WordTest words;

    /** What Hunspell suggests for the garbled words of these tests, as a map, so the test is quick and fixed. */
    private static final Map<String, List<String>> SUGGESTIONS = Map.of(
            "brakc", List.of("brake", "brack", "brick"),
            "flmid", List.of("fluid", "flamed"),
            "levcl", List.of("level", "lovely"),
            "chcck", List.of("check", "chalk"));

    @BeforeAll
    static void load() {
        words = new SpellingVocabulary(new SpellingProperties("classpath:dictionaries/en_US"), new DefaultResourceLoader())
                .wordTest(Set.of(), Set.of());
    }

    private static Unit.Prose prose(int element, String text) {
        return new Unit.Prose(text, List.of(new ElementRef(0, element, BBox.NONE)));
    }

    private static Section root(Unit... units) {
        return new Section(SectionKind.ROOT, null, "", 0, false, List.of(units), List.of());
    }

    private static GarbleReport.Result report(Section root, List<String> asked) {
        return GarbleReport.report(root, words, w -> {
            asked.add(w);
            return SUGGESTIONS.getOrDefault(w, List.of());
        }, GarbleReport.Settings.DEFAULTS);
    }

    @Test
    void aBlockOfMisreadWordsIsReportedWithItsSuggestions() {
        // An OCR misreading: "brake fluid level" with c for e and m for u.
        Section root = root(
                prose(1, "Always check the brake fluid level before you drive the truck each morning."),
                prose(2, "Remove the cap and chcck the brakc flmid levcl in the reservoir now."),
                prose(3, "Then chcck the brakc lines for leaks."));
        List<String> asked = new ArrayList<>();

        GarbleReport.Result r = report(root, asked);

        assertEquals(3, r.texts());
        assertEquals(2, r.garbledTexts());
        assertEquals(List.of("brakc", "chcck", "flmid", "levcl"),
                r.words().stream().map(GarbleReport.Word::word).toList(), "most frequent first, then by word");
        GarbleReport.Word brakc = r.words().getFirst();
        assertEquals(2, brakc.occurrences());
        assertEquals(List.of(2, 3), brakc.elementIndexes());
        assertEquals(List.of("brake", "brack", "brick"), brakc.suggestions());
        assertEquals(List.of("brake"), brakc.inDocument(), "the readable first text uses brake");
        assertEquals(4, r.singleDocumentSuggestion());
        assertEquals(List.of("brakc", "chcck", "flmid", "levcl"), asked, "each distinct word asked once");
    }

    @Test
    void readableTextNamesAndShortWordsAreNoGarble() {
        Section root = root(
                prose(1, "Peterbilt and PACCAR trucks use the MX-13 engine with SCR and DPF."),
                prose(2, "Check the coolant level when the engine is cold."),
                prose(3, "an ok xy"));

        GarbleReport.Result r = report(root, new ArrayList<>());

        assertEquals(0, r.garbledTexts());
        assertTrue(r.words().isEmpty());
        assertEquals(List.of("and", "trucks", "use", "the", "engine", "with"),
                GarbleReport.counted("Peterbilt and PACCAR trucks use the MX-13 engine with SCR and DPF.").subList(0, 6));
    }

    @Test
    void wordsPastTheLimitAreListedWithoutSuggestions() {
        Section root = root(prose(1, "chcck the brakc flmid levcl and the brakc again"));
        List<String> asked = new ArrayList<>();

        GarbleReport.Result r = GarbleReport.report(root, words, w -> {
            asked.add(w);
            return SUGGESTIONS.getOrDefault(w, List.of());
        }, new GarbleReport.Settings(0.2, 5, 1, 5));

        assertEquals(List.of("brakc"), asked);
        assertEquals(1, r.suggested());
        assertFalse(r.words().get(1).suggested());
        assertTrue(r.words().get(1).suggestions().isEmpty());
    }

    @Test
    void frenchTextIsLeftOut() {
        Section root = root(prose(1, "Vérifiez le niveau du liquide de frein avant de conduire le camion."));

        assertEquals(GarbleReport.Result.NONE, report(root, new ArrayList<>()));
    }
}
