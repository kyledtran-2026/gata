package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.SplitWord;
import net.peaxy.gata.intake.extraction.structure.SplitWordDecision;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A project's decision on a form: JOIN or KEEP only, each the run decision of the same code, and
 * UNDECIDED refused where a reviewer sends one.
 */
class SplitWordDecisionTest {

    @Test
    void eachProjectDecisionIsTheRunDecisionOfTheSameCode() {
        for (SplitWordDecision d : SplitWordDecision.values()) {
            assertThat(d.decision().code()).isEqualTo(d.code());
        }
        assertThat(Arrays.stream(SplitWordDecision.values()).map(SplitWordDecision::decision))
                .containsExactlyInAnyOrder(SplitWord.Decision.JOIN, SplitWord.Decision.KEEP)
                .doesNotContain(SplitWord.Decision.UNDECIDED);
    }

    @Test
    void aReviewerSendsJoinOrKeepInAnyCase() {
        assertThat(SplitWordController.projectDecision("join")).isEqualTo(SplitWordDecision.JOIN);
        assertThat(SplitWordController.projectDecision(" KEEP ")).isEqualTo(SplitWordDecision.KEEP);
    }

    @Test
    void undecidedMissingAndUnknownDecisionsAreRefused() {
        assertThatThrownBy(() -> SplitWordController.projectDecision("UNDECIDED"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("DELETE");
        assertThatThrownBy(() -> SplitWordController.projectDecision(null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("required");
        assertThatThrownBy(() -> SplitWordController.projectDecision("maybe"))
                .isInstanceOf(ResponseStatusException.class);
    }
}
