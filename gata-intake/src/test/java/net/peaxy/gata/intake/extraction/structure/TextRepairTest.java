package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.structure.SplitWord.Decision;
import net.peaxy.gata.intake.extraction.structure.SplitWord.Rule;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Line-break hyphens, decided by the document's own vocabulary. */
class TextRepairTest {

    private static ElementRef ref(int element) {
        return new ElementRef(0, element, new BBox(100, 100, 900, 120));
    }

    private static Unit.Prose prose(int element, String text) {
        return new Unit.Prose(text, List.of(ref(element)));
    }

    private static Section root(Unit... units) {
        return new Section(SectionKind.ROOT, null, "", 0, false, Arrays.asList(units), List.of());
    }

    private static String text(Section s, int unit) {
        return ((Unit.Prose) s.units().get(unit)).text();
    }

    private static SplitWord word(TextRepair.Result r, String form) {
        return r.splitWords().stream().filter(w -> w.key().equals(form.toLowerCase())).findFirst().orElseThrow();
    }

    @Test
    void aWordSpelledWholeElsewhereIsJoined() {
        TextRepair.Result r = TextRepair.repair(root(
                prose(1, "Remove the STA-TOR from the housing."),
                prose(2, "Inspect the STATOR windings."),
                prose(3, "Check the posi- tion of the STATOR and its position sensor.")));

        assertEquals("Remove the STATOR from the housing.", text(r.root(), 0));
        assertEquals("Check the position of the STATOR and its position sensor.", text(r.root(), 2));
        SplitWord stator = word(r, "sta-tor");
        assertEquals(Decision.JOIN, stator.decision());
        assertEquals(Rule.VOCABULARY, stator.rule());
        assertEquals("STATOR", stator.joined());
        assertEquals(1, stator.occurrences());
        assertEquals(2, stator.joinedCount());
        assertEquals(List.of(1), stator.elementIndexes());
        assertEquals(Decision.JOIN, word(r, "posi-tion").decision());
    }

    @Test
    void codesOneLetterPartsAndChainsAreNotCandidates() {
        Section s = root(prose(1, "Install MS51957-28 with an O-RING, a T-BOLT, and point-to-point wiring per AN960-C10L."),
                prose(2, "RING BOLT point to point"));
        TextRepair.Result r = TextRepair.repair(s);

        assertTrue(r.splitWords().isEmpty());
        assertSame(s, r.root());
    }

    @Test
    void theAuthorsHyphenatedSpellingIsKept() {
        TextRepair.Result r = TextRepair.repair(root(
                prose(1, "Use a LOCK-WASHER. Each LOCK-WASHER is single use. Discard the LOCK-WASHER."),
                prose(2, "Lockwasher torque is in Table 2-1.")));

        assertEquals(Decision.KEEP, word(r, "lock-washer").decision());
        assertEquals(Rule.HYPHENATED_MORE_COMMON, word(r, "lock-washer").rule());
        assertTrue(text(r.root(), 0).contains("LOCK-WASHER"));
    }

    @Test
    void aRecurringCompoundIsKeptAndARareUnknownFormIsUndecided() {
        TextRepair.Result r = TextRepair.repair(root(
                prose(1, "Attach the TIE-DOWN. Each TIE-DOWN is rated. Inspect every TIE-DOWN."),
                prose(2, "The HYDRAU-LIC line runs aft.")));

        assertEquals(Rule.RECURRING_COMPOUND, word(r, "tie-down").rule());
        assertEquals(Decision.KEEP, word(r, "tie-down").decision());
        assertEquals(Rule.UNSEEN, word(r, "hydrau-lic").rule());
        assertEquals(Decision.UNDECIDED, word(r, "hydrau-lic").decision());
        assertEquals("The HYDRAU-LIC line runs aft.", text(r.root(), 1));
    }

    @Test
    void aPrefixIsUndecidedEvenWhenTheJoinedWordExists() {
        // "re-cover" (cover again) is not "recover"; the vocabulary cannot tell.
        TextRepair.Result r = TextRepair.repair(root(
                prose(1, "Re-cover the seat. Recover the fluid. Recover all spills."),
                prose(2, "Pre- and post-test checks.")));

        assertEquals(Rule.PREFIX, word(r, "re-cover").rule());
        assertEquals(Decision.UNDECIDED, word(r, "re-cover").decision());
        assertEquals("Re-cover the seat. Recover the fluid. Recover all spills.", text(r.root(), 0));
        assertEquals(Rule.PREFIX, word(r, "pre-and").rule());
    }

    @Test
    void tableCellsAreEvidenceButAreNotRepaired() {
        HtmlTable grid = HtmlTable.of(List.of(List.of("Item", "Part"), List.of("1", "BRA-CKET"), List.of("2", "BRACKET"), List.of("3", "BRACKET ASSY")));
        Unit.Table table = new Unit.Table(Caption.parse("Table 3-2 BRA-CKET Parts"), "", grid,
                List.of(new Unit.TablePart(ref(5), null, Unit.TablePart.Status.EXTRACTED, grid)));
        TextRepair.Result r = TextRepair.repair(root(prose(1, "Remove the BRA-CKET."), table));

        assertEquals("Remove the BRACKET.", text(r.root(), 0));
        Unit.Table repaired = (Unit.Table) r.root().units().get(1);
        assertEquals("Table 3-2 BRACKET Parts", repaired.caption().text());
        assertEquals(Caption.Kind.TABLE, repaired.caption().kind());
        assertEquals("3-2", repaired.caption().number());
        assertSame(grid, repaired.table());
        // Two in text and caption; the cell's own BRA-CKET is not counted or changed.
        assertEquals(2, word(r, "bra-cket").occurrences());
        assertEquals(List.of(1, 5), word(r, "bra-cket").elementIndexes());
    }

    @Test
    void titlesListsAdmonitionsAndFiguresAreRepairedButCodeIsNot() {
        Section child = new Section(SectionKind.NUMBERED, "6-4.3", "PUMP RE-MOVAL AND IN-STALLATION", 3, false,
                List.of(new Unit.Admonition(AdmonitionKind.CAUTION, "Support the PUMP before re-moving bolts.", List.of(ref(7))),
                        new Unit.ListUnit(List.of("a. Disconnect the HOSE-ASSY.", "b. Re-move the PUMP."), false, ref(8)),
                        new Unit.Figure(Unit.FigureKind.IMAGE, Caption.parse("Figure 6-2 IN-STALLATION"), "", null, "", false, ref(9)),
                        new Unit.Code(null, "", "pump-ctl --in-stallation", ref(10)),
                        prose(11, "Complete the INSTALLATION and record the installation.")),
                List.of());
        Section root = new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(child));
        TextRepair.Result r = TextRepair.repair(root);

        Section s = r.root().children().getFirst();
        assertEquals("PUMP RE-MOVAL AND INSTALLATION", s.title()); // "re" is a prefix: undecided
        assertEquals("Figure 6-2 INSTALLATION", ((Unit.Figure) s.units().get(2)).caption().text());
        assertEquals("pump-ctl --in-stallation", ((Unit.Code) s.units().get(3)).text());
        assertEquals(Decision.JOIN, word(r, "in-stallation").decision());
        assertEquals(2, word(r, "in-stallation").occurrences()); // the title and the figure, not the code
        assertEquals(List.of(9), word(r, "in-stallation").elementIndexes()); // a title has no element
    }

    @Test
    void aProjectDecisionComesBeforeTheRules() {
        // The model judged HYDRAU-LIC broken; a reviewer overturned the vocabulary's JOIN of LOCK-NUT.
        TextRepair.Result r = TextRepair.repair(root(
                        prose(1, "The HYDRAU-LIC line and the LOCK-NUT."),
                        prose(2, "Torque the LOCKNUT. Replace each LOCKNUT.")),
                Map.of("hydrau-lic", Decision.JOIN, "lock-nut", Decision.KEEP, "sta-tor", Decision.JOIN));

        assertEquals("The HYDRAULIC line and the LOCK-NUT.", text(r.root(), 0));
        assertEquals(Rule.DECIDED, word(r, "hydrau-lic").rule());
        assertEquals(Decision.JOIN, word(r, "hydrau-lic").decision());
        assertEquals(Rule.DECIDED, word(r, "lock-nut").rule());
        assertEquals(Decision.KEEP, word(r, "lock-nut").decision());
        assertEquals(2, r.splitWords().size()); // a decision for a form the document lacks adds nothing
    }

    @Test
    void anUndecidedDecisionIsIgnored() {
        TextRepair.Result r = TextRepair.repair(root(prose(1, "STA-TOR STATOR")), Map.of("sta-tor", Decision.UNDECIDED));

        assertEquals(Rule.VOCABULARY, word(r, "sta-tor").rule());
    }

    @Test
    void reportIsMostFrequentFirstAndCountsByDecision() {
        TextRepair.Result r = TextRepair.repair(root(
                prose(1, "TIE-DOWN TIE-DOWN TIE-DOWN STA-TOR STATOR HYDRAU-LIC")));

        assertEquals("TIE-DOWN", r.splitWords().getFirst().form());
        assertEquals(1, r.count(Decision.JOIN));
        assertEquals(1, r.count(Decision.KEEP));
        assertEquals(1, r.count(Decision.UNDECIDED));
    }

    /**
     * A small word test in place of the dictionary: the words below, compared without case, the
     * short-word rule of {@link WordTest}, and "stator" as a project word.
     */
    private static final WordTest WORDS = new WordTest(
            w -> Set.of("position", "pull", "down", "hydraulic", "bracket", "cover", "recover", "into", "lock",
                    "washer", "lockwasher", "tie").contains(w.toLowerCase()),
            Set.of(), Set.of("stator"));

    @Test
    void aWordTheDictionaryKnowsIsJoinedWithoutBeingPrintedWhole() {
        TextRepair.Result r = TextRepair.repair(root(prose(1, "Check the POSI- TION of the HYDRAU-LIC line.")),
                Map.of(), WORDS);

        assertEquals("Check the POSITION of the HYDRAULIC line.", text(r.root(), 0));
        assertEquals(Rule.SPELLED, word(r, "posi-tion").rule());
        assertEquals(Decision.JOIN, word(r, "posi-tion").decision());
        assertEquals(0, word(r, "posi-tion").joinedCount());
    }

    @Test
    void twoWordsAreNotSpelledAndFollowTheOtherRules() {
        TextRepair.Result r = TextRepair.repair(root(prose(1, "Pull-down the lever and move it in-to place.")),
                Map.of(), WORDS);

        assertEquals(Rule.UNSEEN, word(r, "pull-down").rule());
        assertEquals(Rule.UNSEEN, word(r, "in-to").rule(), "\"in\" and \"to\" are short words");
        assertEquals("Pull-down the lever and move it in-to place.", text(r.root(), 0));
    }

    @Test
    void aProjectWordJoinsABrokenWordPrintedOftenBeforeItCountsAsACompound() {
        TextRepair.Result r = TextRepair.repair(root(
                prose(1, "Remove the STA-TOR. Clean the STA-TOR. Install the STA-TOR.")), Map.of(), WORDS);

        assertEquals("Remove the STATOR. Clean the STATOR. Install the STATOR.", text(r.root(), 0));
        assertEquals(Rule.SPELLED, word(r, "sta-tor").rule());
    }

    @Test
    void theSpelledRuleComesAfterThePrefixTheVocabularyAndAProjectDecision() {
        TextRepair.Result r = TextRepair.repair(root(
                        prose(1, "Re-cover the seat. Use a LOCK-WASHER. Each LOCK-WASHER is new. Fit the TIE-DOWN."),
                        prose(2, "Lockwasher torque is in Table 2-1.")),
                Map.of("tie-down", Decision.KEEP), WORDS);

        assertEquals(Rule.PREFIX, word(r, "re-cover").rule());
        assertEquals(Rule.HYPHENATED_MORE_COMMON, word(r, "lock-washer").rule());
        assertEquals(Rule.DECIDED, word(r, "tie-down").rule());
    }

    @Test
    void withoutAWordTestTheRulesAreAsBefore() {
        TextRepair.Result r = TextRepair.repair(root(prose(1, "Check the POSI- TION.")), Map.of(), null);

        assertEquals(Rule.UNSEEN, word(r, "posi-tion").rule());
        assertEquals("Check the POSI- TION.", text(r.root(), 0));
    }

    @Test
    void theRuleCheckOfTheLatestMigrationHoldsEveryRule() throws java.io.IOException {
        try (var in = TextRepairTest.class.getResourceAsStream("/db/migration/V1_21__split_word_spelled_rule.sql")) {
            String sql = new String(java.util.Objects.requireNonNull(in, "V1_21 on the classpath").readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            for (Rule rule : Rule.values()) {
                assertTrue(sql.contains("'" + rule.code() + "'"), rule + " in the rule check");
            }
        }
    }
}
