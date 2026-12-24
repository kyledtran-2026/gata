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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The letter-spacing repair over a document's section tree: document words, the document gate, the fields read. */
class LetterSpacingRepairTest {

    private static final LetterSpacing.Settings SETTINGS = LetterSpacing.Settings.DEFAULTS;
    private static WordTest words;

    @BeforeAll
    static void load() {
        words = new SpellingVocabulary(new SpellingProperties("classpath:dictionaries/en_US"), new DefaultResourceLoader())
                .wordTest(Set.of(), Set.of());
    }

    private static Unit.Prose prose(int element, String text) {
        return new Unit.Prose(text, List.of(new ElementRef(0, element, BBox.NONE)));
    }

    private static Section root(String title, Unit... units) {
        Section chapter = new Section(SectionKind.TITLED, null, title, 1, false, List.of(units), List.of());
        return new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(chapter));
    }

    private static List<String> texts(Section root) {
        List<String> out = new ArrayList<>();
        for (Unit u : root.children().getFirst().units()) {
            out.add(u instanceof Unit.Prose p ? p.text() : u.toString());
        }
        return out;
    }

    @Test
    void aNamePrintedCleanlyTwiceJoinsWhereItIsSpaced() {
        Section root = root("Peterbilt Trucks Operator's Manual",
                prose(1, "Peterbilt Trucks builds conventional and cab-over models for every vocation and route."),
                prose(2, "Th is ma n u a l desc ri bes your Pe te rb il t vehi cle and its e ng i n e , cab and frame."));

        LetterSpacingRepair.Result r = LetterSpacingRepair.repair(root, words, SETTINGS);

        assertEquals("This manual describes your Peterbilt vehicle and its engine, cab and frame.", texts(r.root()).get(1));
        assertEquals(1, r.summary().documentWords(), "peterbilt; known words are not document words");
        assertTrue(r.clauses().stream().allMatch(c -> c.outcome() == SpacedClause.Outcome.REPAIRED));
        assertEquals(2, r.clauses().getFirst().elementIndex());
    }

    @Test
    void aLetterSpacedDocumentHasItsShortTextsAndTitlesRepairedToo() {
        Section root = root("D iesel Exhaust F l u id",
                prose(1, "I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m."),
                prose(2, "Check the co n d i ti o n of the g u id el i n es before you start the e ng i n e ."),
                prose(3, "Sta rt the e ng i n e"));

        LetterSpacingRepair.Result r = LetterSpacingRepair.repair(root, words, SETTINGS);

        assertTrue(r.summary().documentSpaced());
        assertEquals("Diesel Exhaust Fluid", r.root().children().getFirst().title());
        assertEquals("Start the engine", texts(r.root()).get(2));
        assertEquals(-1, r.clauses().getFirst().elementIndex(), "a title has no element");
        assertEquals(4, r.summary().gated());
    }

    @Test
    void aCleanDocumentKeepsItsStrayLetters() {
        Unit.Prose stray = prose(2, "Set switch A to position B");
        Section root = root("Controls",
                prose(1, "Set the parking brake before you leave the cab, and turn the ignition switch off."),
                stray);

        LetterSpacingRepair.Result r = LetterSpacingRepair.repair(root, words, SETTINGS);

        assertFalse(r.summary().documentSpaced());
        assertSame(root, r.root(), "nothing changed, so the tree is the same object");
        assertTrue(r.clauses().isEmpty());
    }

    @Test
    void codeAndTableCellsAreNotTouched() {
        Unit.Code code = new Unit.Code(null, "", "s ta rt e ng i n e", new ElementRef(0, 3, BBox.NONE));
        Section root = root("Start",
                prose(1, "I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m."),
                code);

        LetterSpacingRepair.Result r = LetterSpacingRepair.repair(root, words, SETTINGS);

        assertSame(code, r.root().children().getFirst().units().get(1));
    }

    @Test
    void theSummaryCountsTheOutcomes() {
        Section root = root("Engine",
                prose(1, "I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m."),
                prose(2, "The Kz rq tt truck has an e ng i n e rated for cold weathe r and hot d ese rt use."));

        LetterSpacingRepair.Summary s = LetterSpacingRepair.repair(root, words, SETTINGS).summary();

        assertEquals(2, s.repaired());
        assertEquals(1, s.unresolved());
        assertEquals(0, s.ambiguous());
    }

    @Test
    void aFrenchSectionIsLeftAloneAndDoesNotMakeTheDocumentSpaced() {
        // Bilingual manuals: "tous les" must not become the English word "tousles".
        Unit.Prose french = prose(2, "Graissage sous pression tous les 6 mois ou 40 000 km (25 000 milles).");
        Section root = root("Steer axle",
                prose(1, "Pressure lubricate every 6 months or 25,000 miles (40,000 km) with a lithium grease."),
                french,
                prose(3, "Le présent manuel illustre et décrit le fonctionnement des fonctions et de l’équipement."));

        LetterSpacingRepair.Result r = LetterSpacingRepair.repair(root, words, SETTINGS);

        assertSame(root, r.root(), "nothing changed");
        assertFalse(r.summary().documentSpaced());
        assertEquals(2, r.summary().otherLanguage());
        assertTrue(r.clauses().isEmpty());
    }

    @Test
    void theProjectsReadingsAreAppliedAndCounted() {
        String spaced = "accel e rated corrosion (rust) ca n occu r on u nd erbody pa rts su ch as fu el l i n es .";
        Section root = root("D iesel Exhaust F l u id",
                prose(1, "I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m."),
                prose(2, spaced));

        LetterSpacingRepair.Result r = LetterSpacingRepair.repair(root, words, SETTINGS,
                java.util.Map.of(LetterSpacing.clauseKey(spaced),
                        "accelerated corrosion (rust) can occur on underbody parts such as fuel lines."));

        assertEquals("accelerated corrosion (rust) can occur on underbody parts such as fuel lines.", texts(r.root()).get(1));
        assertEquals(1, r.summary().decided());
        assertEquals(0, r.summary().unresolved());
    }

    @Test
    void aSplitTitleOfASpacedDocumentIsRepairedAndNoName() {
        Section root = root("Noise Control System - Mai ntenance Log",
                prose(1, "I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m."),
                prose(2, "Record the Mai ntenance checks in the Mai ntenance log."));

        LetterSpacingRepair.Result r = LetterSpacingRepair.repair(root, words, SETTINGS);

        assertEquals("Noise Control System - Maintenance Log", r.root().children().getFirst().title());
        assertEquals("Record the Maintenance checks in the Maintenance log.", texts(r.root()).get(1));
        assertFalse(LetterSpacingRepair.documentWords(List.of("Record the Mai ntenance checks in the Mai ntenance log."),
                words).contains("ntenance"), "a text with a split gives no names");
    }
}
