package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.profile.BuiltinProfiles;
import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.spelling.SpellingProperties;
import net.peaxy.gata.intake.extraction.spelling.SpellingVocabulary;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.paragraph;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The project's readings of letter-spaced clauses reach the repair through StructureBuilder.build. */
class StructureBuilderSpacingDecisionTest {

    private static final DocumentConventions GENERIC = new PatternConventions(
            BuiltinProfiles.load(new YAMLMapper()).get(BuiltinProfiles.FALLBACK).profile());

    @Test
    void aStoredReadingIsUsedInTheBuiltDocument() {
        String spaced = "accel e rated corrosion (rust) ca n occu r on u nd erbody pa rts su ch as fu el l i n es .";
        String reading = "accelerated corrosion (rust) can occur on underbody parts such as fuel lines.";
        WordTest words = new SpellingVocabulary(new SpellingProperties("classpath:dictionaries/en_US"),
                new DefaultResourceLoader()).wordTest(Set.of(), Set.of());
        TextRepairInputs inputs = new TextRepairInputs(Map.of(), words, LetterSpacing.Settings.DEFAULTS,
                Map.of(LetterSpacing.clauseKey(spaced), reading));
        ContentList list = contentList(page(
                paragraph("I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m.",
                        100, 100),
                paragraph(spaced, 100, 140)));

        StructuredDocument doc = StructureBuilder.build(list, GENERIC, inputs);

        List<String> texts = doc.root().units().stream().map(u -> ((Unit.Prose) u).text()).toList();
        assertEquals(reading, texts.get(1));
        assertEquals(1, doc.letterSpacing().decided(), "StructureBuilder passes inputs.spacingDecisions() on");
    }
}
