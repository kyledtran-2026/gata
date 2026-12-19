package net.peaxy.gata.intake.ingestion.step;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ModelServiceTest {

    @Test
    void eachServiceListsTheStepsThatCallIt() {
        assertThat(ModelService.MINERU.steps()).containsExactly(Step.PARSE_MINERU);
        assertThat(ModelService.VISION.steps()).containsExactly(Step.DESCRIBE_IMAGES, Step.REREAD_TABLE_PAGES);
        assertThat(ModelService.CHAT.steps()).containsExactly(Step.EXTRACT_TABLES, Step.CONTEXT_LINES, Step.QUESTIONS);
        assertThat(ModelService.EMBEDDING.steps()).containsExactly(Step.EMBED);
    }

    @Test
    void stepsWithoutAServiceHaveNone() {
        for (Step step : List.of(Step.UPLOAD, Step.PARSE_AUTHORED, Step.CHUNK, Step.COMPLETED)) {
            assertThat(step.service()).as(step.toString()).isNull();
            assertThat(ModelService.of(step.id())).as(step.toString()).isEmpty();
        }
    }

    @Test
    void ofFindsTheServiceByStepId() {
        assertThat(ModelService.of(310)).contains(ModelService.VISION);
        assertThat(ModelService.of(600)).contains(ModelService.CHAT);
        assertThat(ModelService.of(450)).isEmpty();
    }

    @Test
    void noStepIsListedByTwoServices() {
        List<Step> listed = Arrays.stream(ModelService.values()).flatMap(s -> s.steps().stream()).toList();
        assertThat(listed).doesNotHaveDuplicates();
        assertThat(Step.ids(listed)).isSorted();
    }
}
