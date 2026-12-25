package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.baseline.BaselineIndexer.Index;
import net.peaxy.gata.intake.baseline.BaselineIndexer.Source;
import net.peaxy.gata.intake.embedding.token.EstimatingTokenCounter;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver.Resolved;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.profile.ProfileParser;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.ingestion.settings.DocumentSubjectRepository;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static net.peaxy.gata.intake.baseline.BaselineFixtures.PROFILE;
import static net.peaxy.gata.intake.baseline.BaselineFixtures.run;
import static net.peaxy.gata.intake.baseline.BaselineFixtures.space;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Both levels from one run: the parser's own text against the structure's, graded by the same page labels. */
class BaselineIndexerTest {

    private static final ElementRef REF = new ElementRef(3, 1, BBox.NONE);

    /** The parser's own text, letter-spaced; the structure below holds it repaired. */
    private static final ContentList ORIGINAL = new ContentList(List.of(new ContentList.Page(3,
            List.of(new Block.Paragraph(REF, RichText.of("Drain the a ir tanks daily."))))));

    private static Source source() {
        Section brakes = new Section(SectionKind.CHAPTER, null, "CHAPTER 4 BRAKES", 1, false,
                List.of(new Unit.Prose("Drain the air tanks daily.", List.of(REF))), List.of());
        Section root = new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(brakes));
        StructuredDocument doc = new StructuredDocument("Operator's Manual", null, "test", root, Map.of(3, "4-6"), List.of());
        ProfileRow profile = new ProfileRow(PROFILE.id(), null, PROFILE.name(), PROFILE.version(), "", "", "", true,
                BaselineFixtures.COMPLETED);
        return new Source(run(1), new Resolved(profile,
                new PatternConventions(ProfileParser.parse(Map.of("name", PROFILE.name()))),
                ExtractionProfileResolver.Source.RUN), doc);
    }

    private static BaselineIndexer indexer(Optional<ContentList> original) {
        ContentLists lists = new ContentLists(null, null) {
            @Override
            public Optional<ContentList> loadOriginal(String runPrefix) {
                return original;
            }
        };
        DocumentSubjectRepository subjects = new DocumentSubjectRepository(null) {
            @Override
            public String find(UUID documentId) {
                return "Peterbilt Model 520";
            }
        };
        return new BaselineIndexer(lists, null, null, null, subjects, EstimatingTokenCounter.INSTANCE,
                new BaselineProperties(new BaselineProperties.Simple(400, 60)));
    }

    @Test
    void simpleIsTheParsersTextUnderTheFileNameWithTheStructuresPageLabels() {
        Index simple = indexer(Optional.of(ORIGINAL)).index(source(), BaselineLevel.SIMPLE, space(1));

        assertEquals(1, simple.drafts().size());
        BaselineDraft d = simple.drafts().getFirst();
        assertEquals("manual-1.pdf", d.header());
        assertEquals("Drain the a ir tanks daily.", d.text());
        assertEquals(List.of("4-6"), d.pageLabels());
        assertEquals(Map.of("targetTokens", 400, "overlapTokens", 60), simple.recipe().settings());
    }

    @Test
    void structureIsTheRepairedTextUnderSubjectTitleAndSectionWithTheRunsProfile() {
        Index structure = indexer(Optional.empty()).index(source(), BaselineLevel.STRUCTURE, space(1));

        assertEquals(1, structure.drafts().size());
        BaselineDraft d = structure.drafts().getFirst();
        assertEquals("Peterbilt Model 520: Operator's Manual\nCHAPTER 4 BRAKES", d.header());
        assertEquals("Drain the air tanks daily.", d.text());
        assertEquals(List.of("4-6"), d.pageLabels());
        assertEquals(BaselineRecipe.structure(PROFILE), structure.recipe());
    }

    @Test
    void aRunWithoutAContentListSaysWhereItLooked() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> indexer(Optional.empty()).index(source(), BaselineLevel.SIMPLE, space(1)));
        assertEquals("No content list is stored under runs/1/", e.getMessage());
    }
}
