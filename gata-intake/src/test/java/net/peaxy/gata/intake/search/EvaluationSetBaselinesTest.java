package net.peaxy.gata.intake.search;

import net.peaxy.gata.intake.baseline.BaselineLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@code baselines} as a posted set writes it. */
class EvaluationSetBaselinesTest {

    /** parse uses neither collaborator. */
    private final EvaluationService evaluation = new EvaluationService(null, null);

    @Test
    void baselinesAreReadFromYamlAndJson() {
        assertThat(evaluation.parse("baselines: [SIMPLE, STRUCTURE]\nquestions: []").baselines())
                .containsExactly(BaselineLevel.SIMPLE, BaselineLevel.STRUCTURE);
        assertThat(evaluation.parse("{\"baselines\":[\"SIMPLE\"],\"questions\":[]}").baselines())
                .containsExactly(BaselineLevel.SIMPLE);
        assertThat(evaluation.parse("questions: []").baselines()).isNull();
    }

    @Test
    void anUnknownLevelIsInvalid() {
        assertThatThrownBy(() -> evaluation.parse("baselines: [RAW]")).isInstanceOf(SearchException.Invalid.class);
    }

    @Test
    void theStoredSetsConstructorHasNoBaselines() {
        assertThat(new EvaluationSet(null, null, null, null, null, List.of()).baselines()).isNull();
    }
}
