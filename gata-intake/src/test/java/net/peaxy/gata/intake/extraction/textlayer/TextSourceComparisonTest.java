package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.extraction.textlayer.TextSourceComparison.Verdict;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The texts are page 4-6 of the Peterbilt Trucks conventional operators manual: MinerU's reading and a viewer's copy. */
class TextSourceComparisonTest {

    private static final String MINERU = "I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the "
            + "el ectri ca l syste m a nd cra n ki ng motor. U si ng the specia l cold sta rti ng eq u i p me nt wi l l "
            + "h e l p sta rti n g .";
    private static final String VIEWER = "In cold weather, fast engine starting helps relieve the loads on the "
            + "electrical system and cranking motor. Using the special cold starting equipment will help starting.";

    @Test
    void theSameLettersWithOtherBreaksDifferInSpacingOnly() {
        assertThat(TextSourceComparison.compare(MINERU, VIEWER)).isEqualTo(Verdict.SPACING);
    }

    @Test
    void valuesSpacedApartAreStillTheSameLetters() {
        assertThat(TextSourceComparison.compare("idling faster th a n 1 0 0 0 rp m .", "idling faster than 1000 rpm."))
                .isEqualTo(Verdict.SPACING);
        assertThat(TextSourceComparison.compare("3 -4 1", "3-41")).isEqualTo(Verdict.SPACING);
    }

    @Test
    void extraWhitespaceAloneIsTheSame() {
        assertThat(TextSourceComparison.compare("Cold  Weather ", "Cold Weather")).isEqualTo(Verdict.SAME);
    }

    @Test
    void aDifferentCharacterIsDifferent() {
        assertThat(TextSourceComparison.compare("Torque to 55-75 lb. in.", "Torque to 55-76 lb. in."))
                .isEqualTo(Verdict.DIFFERENT);
        // A box that caught a neighbour's line.
        assertThat(TextSourceComparison.compare("Cold Weather", "Cold Weather In cold weather"))
                .isEqualTo(Verdict.DIFFERENT);
    }

    @Test
    void ligaturesAndSoftHyphensCountAsTheirLetters() {
        assertThat(TextSourceComparison.compare("ﬁ lter pres\u00ADsure", "filter pressure")).isEqualTo(Verdict.SPACING);
    }

    @Test
    void almostNothingFromPdfboxIsNoTextLayer() {
        assertThat(TextSourceComparison.compare("WARNING!", "")).isEqualTo(Verdict.EMPTY);
        assertThat(TextSourceComparison.compare("A", " A ")).isEqualTo(Verdict.EMPTY);
    }

    @Test
    void letterSpacingIsTheStageZeroRule() {
        assertThat(TextSourceComparison.letterSpaced(MINERU)).isTrue();
        assertThat(TextSourceComparison.letterSpaced(VIEWER)).isFalse();
        // "a" and "I" are words; three words are too few to judge.
        assertThat(TextSourceComparison.letterSpaced("I have a truck and a trailer to check")).isFalse();
        assertThat(TextSourceComparison.letterSpaced("F u el")).isFalse();
    }

    @Test
    void wordPiecesAreShortLetterTokensThatAreNotWords() {
        assertThat(TextSourceComparison.fragments("e ng i n e sta rti ng")).isEqualTo(5); // e, ng, n, e, ng; "i" is a word
        assertThat(TextSourceComparison.fragments("en gine")).isEqualTo(1);
        assertThat(TextSourceComparison.fragments("Do it, or go up to the cab.")).isZero();
        assertThat(TextSourceComparison.fragments("4 -6 ( 0 3/ 1 7 )")).as("digits are not pieces of words").isZero();
    }

    @Test
    void verdictsAreReadInAnyCase() {
        assertThat(Verdict.parse("spacing")).isEqualTo(Verdict.SPACING);
        assertThatThrownBy(() -> Verdict.parse("close"))
                .hasMessage("Unknown verdict 'close'; use one of SAME, SPACING, DIFFERENT, EMPTY");
    }
}
