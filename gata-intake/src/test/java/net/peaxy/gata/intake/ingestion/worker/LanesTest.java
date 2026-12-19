package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.Step;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LanesTest {

    private static final WorkerProperties.LaneSettings LLM =
            new WorkerProperties.LaneSettings(List.of(Step.DESCRIBE_IMAGES, Step.REREAD_TABLE_PAGES, Step.EXTRACT_TABLES,
                    Step.CHUNK, Step.CONTEXT_LINES, Step.QUESTIONS), 1);

    @Test
    void settingsBecomeLanesWithTheirSteps() {
        Lanes lanes = new Lanes(Lanes.of(Map.of("llm", LLM)));

        assertEquals(Set.of(Step.DESCRIBE_IMAGES, Step.REREAD_TABLE_PAGES, Step.EXTRACT_TABLES, Step.CHUNK,
                Step.CONTEXT_LINES, Step.QUESTIONS), lanes.allSteps());
        assertEquals("llm", lanes.laneOf(Step.CHUNK).orElseThrow().name());
        assertEquals(Optional.empty(), lanes.laneOf(Step.PARSE_MINERU));
        assertEquals(1, lanes.find("llm").orElseThrow().capacity());
        assertEquals(Set.of("llm"), lanes.names());
    }

    @Test
    void aStepInTwoLanesStopsStartup() {
        Map<String, WorkerProperties.LaneSettings> settings = Map.of(
                "llm", LLM,
                "vision", new WorkerProperties.LaneSettings(List.of(Step.DESCRIBE_IMAGES), 1));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new Lanes(Lanes.of(settings)));
        assertTrue(e.getMessage().contains("step 300 (describe_images) is in lanes 'llm' and 'vision'"), e.getMessage());
    }

    @Test
    void theFirstAndLastStepsCannotBeLaneSteps() {
        assertThrows(IllegalArgumentException.class, () -> new Lane("llm", Set.of(Step.UPLOAD, Step.DESCRIBE_IMAGES), 1));
        assertThrows(IllegalArgumentException.class, () -> new Lane("llm", Set.of(Step.QUESTIONS, Step.COMPLETED), 1));
    }

    @Test
    void aLaneNeedsStepsCapacityAndAStorableName() {
        assertThrows(IllegalArgumentException.class, () -> new Lane("llm", Set.of(), 1));
        assertThrows(IllegalArgumentException.class, () -> new Lane("llm", Set.of(Step.DESCRIBE_IMAGES), 0));
        assertThrows(IllegalArgumentException.class, () -> new Lane("LLM lane", Set.of(Step.DESCRIBE_IMAGES), 1));
        assertThrows(IllegalArgumentException.class, () -> new Lane("x".repeat(41), Set.of(Step.DESCRIBE_IMAGES), 1));
    }

    @Test
    void laneStepsNoStepListUsesAreReported() {
        Lanes lanes = new Lanes(Lanes.of(Map.of("llm",
                new WorkerProperties.LaneSettings(List.of(Step.DESCRIBE_IMAGES, Step.EXTRACT_TABLES), 1))));

        assertEquals(Set.of(Step.EXTRACT_TABLES), lanes.unknownSteps(
                Set.of(Step.UPLOAD, Step.PARSE_MINERU, Step.DESCRIBE_IMAGES, Step.CHUNK, Step.COMPLETED)));
    }

    @Test
    void noLanesMeansNoLaneSteps() {
        assertTrue(Lanes.NONE.allSteps().isEmpty());
        assertTrue(Lanes.NONE.all().isEmpty());
    }

    @Test
    void stepIdsAreWrittenAsAPostgresArray() {
        // Sorted by id whatever the order given, as Postgres compares the array with the run's steps.
        assertEquals("{300,310,400}", RunRepository.array(Set.of(Step.CHUNK, Step.DESCRIBE_IMAGES, Step.REREAD_TABLE_PAGES)));
        assertEquals("{}", RunRepository.array(Set.of()));
    }
}
