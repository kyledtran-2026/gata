package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.spelling.SpellingProperties;
import net.peaxy.gata.intake.extraction.spelling.SpellingVocabulary;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The letter-spacing repair of one text, with the real dictionary. The texts are MinerU's reading of
 * the Peterbilt Trucks conventional operator's manual (2017), whose text layer places glyphs one by one.
 */
class LetterSpacingTest {

    private static final LetterSpacing.Settings SETTINGS = LetterSpacing.Settings.DEFAULTS;
    private static WordTest words;

    @BeforeAll
    static void load() {
        words = new SpellingVocabulary(new SpellingProperties("classpath:dictionaries/en_US"), new DefaultResourceLoader())
                .wordTest(Set.of(), Set.of());
    }

    private static LetterSpacing.Result repair(String text) {
        return LetterSpacing.repair(text, 12, words, SETTINGS);
    }

    @Test
    void thePage46ParagraphIsRepairedInFull() {
        LetterSpacing.Result r = repair("I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the "
                + "el ectri ca l syste m.");

        assertEquals("In cold weather, fast engine starting helps relieve the loads on the electrical system.", r.text());
        assertEquals(2, r.clauses().size(), "one report per clause");
        assertTrue(r.clauses().stream().allMatch(c -> c.outcome() == SpacedClause.Outcome.REPAIRED));
        assertEquals(12, r.clauses().getFirst().elementIndex());
        assertEquals("I n cold weathe r,", r.clauses().getFirst().original());
    }

    @Test
    void aDictionaryWordThatIsOnlyAPieceLosesToTheWholeWord() {
        // "rel" is a dictionary word, so "rel ieve" is a valid reading with "ieve" unknown;
        // "relieve" has no unknown word and wins.
        assertEquals("helps relieve the load on the system.", repair("hel ps rel ieve the load on the syste m.").text());
    }

    @Test
    void longSpacedWordsHaveOneReading() {
        assertEquals("Check the condition of the guidelines before you start the engine.",
                repair("Check the co n d i ti o n of the g u id el i n es before you start the e ng i n e .").text());
    }

    @Test
    void wordsPrintedWholeStayAsPrinted() {
        // "a part" could be "apart" and "in to" "into", but nothing needed joining there.
        LetterSpacing.Result r = repair("Pull a part of the cover in to place and the e ng i n e .");

        assertEquals("Pull a part of the cover in to place and the engine.", r.text());
        assertEquals(SpacedClause.Outcome.REPAIRED, r.clauses().getFirst().outcome());
    }

    @Test
    void aSpanThatReadsTwoWaysIsLeftAsPrintedAndReported() {
        LetterSpacing.Result r = repair("Remove the cover and b e a t the dust off the e ng i n e .");

        assertEquals("Remove the cover and b e a t the dust off the engine.", r.text());
        SpacedClause c = r.clauses().getFirst();
        assertEquals(SpacedClause.Outcome.AMBIGUOUS, c.outcome());
        assertEquals(List.of("b e a t"), c.spans());
        assertTrue(c.fragments().isEmpty());
    }

    @Test
    void theDocumentsVocabularyDecidesASpanThatReadsTwoWays() {
        String text = "O pe rati ng the e ng i n e , b e a t the dust off .";

        assertEquals("Operating the engine, b e a t the dust off.", LetterSpacing.repair(text, 0, words, SETTINGS,
                Map.of("operating", 40, "the", 300)).text(), "no vocabulary for beat or be at: left as printed");
        assertEquals("Operating the engine, beat the dust off.", LetterSpacing.repair(text, 0, words, SETTINGS,
                Map.of("operating", 40, "beat", 3, "be", 1, "at", 50)).text(), "beat used more than be");
    }

    @Test
    void oneLongWordWinsWhenTheVocabularyKnowsNeither() {
        // "fol lowing" (two dictionary words) or "following"; the document uses neither elsewhere.
        assertEquals("the following steps", LetterSpacing.repair("the fol lowi ng steps", 0, words, SETTINGS,
                Map.of("the", 9)).text());
    }

    @Test
    void aNameStaysAsPrintedWithThePiecesJoinedAroundItAndTheRestIsRepaired() {
        LetterSpacing.Result r = repair("The Pe te rb il t truck has an e ng i n e rated for cold weathe r.");

        assertEquals("The Pe te rb il t truck has an engine rated for cold weather.", r.text());
        SpacedClause c = r.clauses().getFirst();
        assertEquals(SpacedClause.Outcome.UNRESOLVED, c.outcome());
        assertEquals(List.of("Pe te rb il t"), c.spans(), "\"Pete\" joined around the pieces is not kept");
        assertEquals(List.of("Pe", "te", "rb", "il", "t"), c.fragments(), "every piece of the span that is no word");
    }

    @Test
    void aProjectWordResolvesTheName() {
        WordTest withName = words.withDocumentWords(Set.of("peterbilt"));

        assertEquals("The Peterbilt truck has an engine.",
                LetterSpacing.repair("The Pe te rb il t truck has an e ng i n e .", 0, withName, SETTINGS).text());
    }

    @Test
    void valuesAndPartNumbersAreNeverJoined() {
        LetterSpacing.Result r = repair("Call 1 -800-473-8372 or torque to 5 5 - 7 5 L b. on the bo l t s of the MX-1 3 .");

        assertTrue(r.text().contains("1 -800-473-8372"));
        assertTrue(r.text().contains("5 5 - 7 5"));
        assertTrue(r.text().contains("MX-1 3"));
        assertTrue(r.text().contains("bolts"));
    }

    @Test
    void punctuationAndParenthesesJoinTheirWord() {
        assertEquals("Diesel Exhaust Fluid (DEF) level", repair("D iesel Exhaust F l u id ( D E F ) l eve l").text());
        assertEquals("the engine, and the hood.", repair("the e ng i n e , a nd the hood .").text());
    }

    @Test
    void aHyphenatedWordJoinsWithItsPieces() {
        assertEquals("an anti-lock braking system", repair("a n a nti-lock b ra ki ng syste m").text());
    }

    @Test
    void cleanTextIsReturnedUnchangedWithoutReports() {
        String clean = "Check the oil level before you start the engine, and add oil if needed.";

        LetterSpacing.Result r = repair(clean);

        assertEquals(clean, r.text());
        assertTrue(r.clauses().isEmpty());
    }

    @Test
    void linesAndTheirSpacesAreKept() {
        assertEquals("  Check the engine.\nStart  it.", repair("  Check the e ng i n e .\nSta rt  it.").text());
    }

    @Test
    void theGateNeedsEnoughWordsAndFragments() {
        LetterSpacing.Counts spaced = LetterSpacing.count("I n cold weathe r, fast e ng i n e sta rti ng", words);
        LetterSpacing.Counts heading = LetterSpacing.count("D iesel Exhaust F l u id", words);
        LetterSpacing.Counts clean = LetterSpacing.count("Set switch A to position B and turn the knob to C.", words);

        assertTrue(spaced.spaced(SETTINGS));
        assertFalse(heading.spaced(SETTINGS), "too few words on its own");
        assertTrue(heading.gated(SETTINGS, true), "but repaired in a letter-spaced document");
        assertFalse(clean.gated(SETTINGS, false), "two stray letters in clean prose");
    }

    @Test
    void settingsAreChecked() {
        assertThrows(IllegalArgumentException.class, () -> new LetterSpacing.Settings(1.5, 8, 10, 4, 0.3));
        assertThrows(IllegalArgumentException.class, () -> new LetterSpacing.Settings(0.25, 8, 1, 4, 0.3));
        assertThrows(IllegalArgumentException.class, () -> new LetterSpacing.Settings(0.25, 8, 10, 4, 0));
    }

    @Test
    void unitsAndAbbreviationsStandAloneAndASpacedUnitJoins() {
        LetterSpacing.Result r = repair("Torque the bo l t s to 5 5 L b . at 1 000 rpm , 40,000 km , SAE oil .");

        assertEquals("Torque the bolts to 5 5 Lb. at 1 000 rpm, 40,000 km, SAE oil.", r.text());
        assertTrue(r.clauses().stream().allMatch(c -> c.outcome() == SpacedClause.Outcome.REPAIRED),
                "km, rpm and SAE are no unread pieces: " + r.clauses());
        assertTrue(LetterSpacing.count("40,000 km and 3,000 rpm", words).fragments() == 0, "units are no fragments");
    }

    @Test
    void frenchAndSpanishTextsAreAnotherLanguage() {
        // The French section of the bilingual steer axle manual: its short words are no English fragments.
        assertTrue(LetterSpacing.otherLanguage("Graissage sous pression tous les 6 mois ou 40 000 km (25 000 milles)."));
        assertTrue(LetterSpacing.otherLanguage("Intervalles de graissage pour essieu avant 20 000 PACCAR"));
        assertTrue(LetterSpacing.otherLanguage("Extrémités de roues de l'essieu directeur"));
        assertTrue(LetterSpacing.otherLanguage("Utilice una grasa de litio para el eje delantero."));
        assertFalse(LetterSpacing.otherLanguage("I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads."));
        assertFalse(LetterSpacing.otherLanguage("Pressure lubricate every 6 months or 25,000 miles (40,000 km)."));
    }

    @Test
    void anUnreadPieceKeepsOnlyTheShortWordNextToItAsPrinted() {
        // "p" at the end of the line fits no word. "clutch" and "transmission" are no chance joins.
        LetterSpacing.Result r = repair("Do not coast with the tra nsm ission i n n e u t ra l o r w i t h t h e c l u tc h p");

        assertEquals("Do not coast with the transmission in neutral or with the clutch p", r.text());
    }

    @Test
    void slashesAndEdgeHyphensSplitTheTokenTheyArePrintedIn() {
        assertEquals("in the inboard/outboard direction.", repair("i n the i n boa rd/outboa rd d i rection .").text());
        assertEquals("a range of low- to high -friction surfaces.",
                repair("a range of l ow- to high -fri cti o n s u rfa ces .").text());
        assertEquals(List.of("rd", "/", "outboa"), LetterSpacing.split("rd/outboa"));
        assertEquals(List.of("3/1/01"), LetterSpacing.split("3/1/01"));
    }

    @Test
    void singleLettersAfterNumbersAndSpacedAbbreviationsStand() {
        LetterSpacing.Result r = repair("Keep above 20 ° F ( - 7 ° C) m i n .");
        assertEquals("Keep above 20 ° F ( - 7 ° C) min.", r.text());
        assertTrue(r.clauses().stream().allMatch(c -> c.outcome() == SpacedClause.Outcome.REPAIRED));
        assertEquals("damage the Diesel Particulate Filter (DPF).",
                repair("damage the Diesel Pa rticu late Fi lter (D P F).").text());
    }

    @Test
    void spacedSpanishIsAnotherLanguage() {
        // Spacing swells the word count; accents and "para" still show the language.
        assertTrue(LetterSpacing.otherLanguage(
                "Arra nq u e a utomáti co activado para q ue operario conozca el estado d e l s i ste m a ."));
        assertFalse(LetterSpacing.otherLanguage("a i r a n d /o r fu e l fi l te rs p a rt i a l l y clogged es la de"));
    }

    @Test
    void aLineEndHyphenPrintedAloneIsCrossedByOneLongWord() {
        assertEquals("all properly engaged before operating the system.",
                repair("a l l p ro pe rly e n - gaged before operati ng the syste m .").text());
        assertEquals("the interaxle differential.", LetterSpacing.repair("the i nte raxl e d iffe re n - ti a l .", 0,
                new WordTest(words, Set.of(), Set.of("interaxle")), SETTINGS).text());
        // Two words: a short word across the hyphen is not taken.
        assertEquals("push it in - to the stop.", repair("push it in - to the stop.").text());
    }

    @Test
    void theEndOfAWordSplitAtItsApostropheStands() {
        LetterSpacing.Result r = repair("See the ope rato r' s m a n u a l fo r fu rth e r i n fo rm ati o n .");
        assertEquals("See the operator' s manual for further information.", r.text());
        assertTrue(r.clauses().stream().allMatch(c -> c.outcome() == SpacedClause.Outcome.REPAIRED));
    }

    private static final String UNDERBODY =
            "accel e rated corrosion (rust) ca n occu r on u nd erbody pa rts su ch as fu el l i n es ,";

    @Test
    void aStoredReadingIsTakenFirstAndReportedDecided() {
        // "underbody" is no dictionary word, so the repair alone leaves "u nd erbody" as printed.
        String reading = "accelerated corrosion (rust) can occur on underbody parts such as fuel lines,";
        assertEquals(SpacedClause.Outcome.UNRESOLVED, repair(UNDERBODY).clauses().getFirst().outcome());

        LetterSpacing.Result r = LetterSpacing.repair(UNDERBODY, 12, words, SETTINGS, Map.of(),
                Map.of(LetterSpacing.clauseKey(UNDERBODY), reading));

        assertEquals(reading, r.text());
        SpacedClause c = r.clauses().getFirst();
        assertEquals(SpacedClause.Outcome.DECIDED, c.outcome());
        assertEquals(UNDERBODY, c.original());
        assertTrue(c.spans().isEmpty() && c.fragments().isEmpty());
        assertEquals(12, c.elementIndex());
    }

    @Test
    void aStoredReadingWithOtherLettersIsIgnored() {
        LetterSpacing.Result r = LetterSpacing.repair(UNDERBODY, 12, words, SETTINGS, Map.of(),
                Map.of(LetterSpacing.clauseKey(UNDERBODY), "accelerated corrosion can occur on the underbody"));

        assertEquals(SpacedClause.Outcome.UNRESOLVED, r.clauses().getFirst().outcome());
    }

    @Test
    void keysAndLettersIgnoreHowTheSpacesFell() {
        assertEquals("u nd erbody pa rts,", LetterSpacing.clauseKey("  u  nd\terbody pa rts, "));
        assertTrue(LetterSpacing.sameLetters("u nd erbody pa rts", "underbody parts"));
        assertFalse(LetterSpacing.sameLetters("u nd erbody pa rts", "underbody part"));
        assertFalse(LetterSpacing.sameLetters("40 ° F", "40 °F."));
    }

    @Test
    void aWordSplitIntoPiecesThatPassForWordsIsASplit() {
        // "Mai" is a dictionary word and "ntenance" is long enough for a name: no fragment, one split.
        LetterSpacing.Counts c = LetterSpacing.count("Noise Control System - Mai ntenance Log", words);

        assertEquals(0, c.fragments());
        assertEquals(1, c.splits());
        assertTrue(c.gated(SETTINGS, true), "repaired in a letter-spaced document");
        assertFalse(c.gated(SETTINGS, false), "left alone in a clean one");
        assertEquals("Noise Control System - Maintenance Log", repair("Noise Control System - Mai ntenance Log").text());
    }

    @Test
    void cleanTextHasNoSplits() {
        assertEquals(0, LetterSpacing.count("Check the brake fluid level before you drive the truck.", words).splits());
        assertEquals(0, LetterSpacing.count("Add a part to the kit, then a second part.", words).splits(),
                "two words that join into a word are both known: no split");
        assertEquals(0, LetterSpacing.count("Peterbilt trucks (Mai) ntenance", words).splits(),
                "a parenthesis between pieces keeps them apart");
    }
}
