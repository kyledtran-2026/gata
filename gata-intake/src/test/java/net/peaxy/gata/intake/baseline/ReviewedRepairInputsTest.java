package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.chunking.TextRepairInputSource;
import net.peaxy.gata.intake.extraction.structure.LetterSpacing;
import net.peaxy.gata.intake.extraction.structure.SplitWord;
import net.peaxy.gata.intake.extraction.structure.TextRepairInputs;
import net.peaxy.gata.intake.extraction.structure.WordTest;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The chat model's decisions stay out of the STRUCTURE level; everything else is step 400's. */
class ReviewedRepairInputsTest {

    private static final UUID DOCUMENT = UUID.fromString("0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6b");

    private final TextRepairInputSource live = mock(TextRepairInputSource.class);
    private final ReviewerDecisionRepository reviewer = mock(ReviewerDecisionRepository.class);
    private final ReviewedRepairInputs inputs = new ReviewedRepairInputs(live, reviewer);

    @Test
    void onlyTheReviewersDecisionsAreApplied() {
        WordTest words = new WordTest(w -> true, Set.of(), Set.of());
        when(live.forDocument(DOCUMENT)).thenReturn(new TextRepairInputs(
                Map.of("hydrau-lic", SplitWord.Decision.JOIN, "tie-down", SplitWord.Decision.KEEP), words,
                LetterSpacing.Settings.DEFAULTS, Map.of("u nd erbody", "underbody", "i nte raxl e", "interaxle")));
        when(reviewer.splitWords(DOCUMENT)).thenReturn(Map.of("tie-down", SplitWord.Decision.KEEP));
        when(reviewer.spacedClauses(DOCUMENT)).thenReturn(Map.of("i nte raxl e", "interaxle"));

        TextRepairInputs reviewed = inputs.forDocument(DOCUMENT);

        assertEquals(Map.of("tie-down", SplitWord.Decision.KEEP), reviewed.splitWordDecisions());
        assertEquals(Map.of("i nte raxl e", "interaxle"), reviewed.spacingDecisions());
        assertSame(words, reviewed.wordTest());
        assertEquals(LetterSpacing.Settings.DEFAULTS, reviewed.letterSpacing());
    }

    @Test
    void withTheLetterSpacingRepairOffNoReadingIsApplied() {
        when(live.forDocument(DOCUMENT)).thenReturn(TextRepairInputs.NONE);
        when(reviewer.splitWords(DOCUMENT)).thenReturn(Map.of());
        when(reviewer.spacedClauses(DOCUMENT)).thenReturn(Map.of("i nte raxl e", "interaxle"));

        TextRepairInputs reviewed = inputs.forDocument(DOCUMENT);

        assertNull(reviewed.wordTest());
        assertTrue(reviewed.spacingDecisions().isEmpty());
    }
}
