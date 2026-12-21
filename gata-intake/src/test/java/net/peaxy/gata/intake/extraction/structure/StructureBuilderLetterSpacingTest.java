package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.profile.BuiltinProfiles;
import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.spelling.SpellingProperties;
import net.peaxy.gata.intake.extraction.spelling.SpellingVocabulary;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static net.peaxy.gata.intake.mineru.content.Fixtures.authoredContentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.paragraph;
import static net.peaxy.gata.intake.mineru.content.Fixtures.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The letter-spacing repair inside StructureBuilder.build: where it runs, and that the hyphen repair follows it. */
class StructureBuilderLetterSpacingTest {

    private static final DocumentConventions GENERIC = new PatternConventions(
            BuiltinProfiles.load(new YAMLMapper()).get(BuiltinProfiles.FALLBACK).profile());
    private static final String SPACED =
            "I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m.";

    private static TextRepairInputs inputs;

    @BeforeAll
    static void load() {
        WordTest words = new SpellingVocabulary(new SpellingProperties("classpath:dictionaries/en_US"),
                new DefaultResourceLoader()).wordTest(Set.of(), Set.of());
        inputs = new TextRepairInputs(Map.of(), words, LetterSpacing.Settings.DEFAULTS);
    }

    private static List<String> texts(StructuredDocument doc) {
        return doc.root().units().stream().map(u -> ((Unit.Prose) u).text()).toList();
    }

    @Test
    void aPdfsLetterSpacedTextIsRepairedAndTheHyphenRepairStillRuns() {
        ContentList list = contentList(page(
                paragraph(SPACED, 100, 100),
                paragraph("Remove the STA-TOR.", 100, 140),
                paragraph("Inspect the STATOR windings.", 100, 180)));

        StructuredDocument doc = StructureBuilder.build(list, GENERIC, inputs);

        assertEquals(List.of("In cold weather, fast engine starting helps relieve the loads on the electrical system.",
                "Remove the STATOR.", "Inspect the STATOR windings."), texts(doc));
        assertEquals(2, doc.spacedClauses().size());
        assertEquals(1, doc.letterSpacing().gated());
        assertEquals(1, doc.splitWords().size());
    }

    @Test
    void withoutAWordTestTheTextStaysAsPrinted() {
        ContentList list = contentList(page(paragraph(SPACED, 100, 100)));

        StructuredDocument doc = StructureBuilder.build(list, GENERIC);

        assertEquals(List.of(SPACED), texts(doc));
        assertTrue(doc.spacedClauses().isEmpty());
        assertEquals(LetterSpacingRepair.Summary.NONE, doc.letterSpacing());
    }

    @Test
    void authoredFilesAndNativeReadingsAreNotRepaired() {
        // An author's spaces are the author's; MinerU's native reading of Word has no text layer.
        StructuredDocument authored = StructureBuilder.build(authoredContentList(page(text(SPACED))), GENERIC, inputs);
        StructuredDocument word = StructureBuilder.build(contentList(page(text(SPACED))), GENERIC, inputs);

        assertEquals(List.of(SPACED), texts(authored));
        assertEquals(List.of(SPACED), texts(word));
    }
}
