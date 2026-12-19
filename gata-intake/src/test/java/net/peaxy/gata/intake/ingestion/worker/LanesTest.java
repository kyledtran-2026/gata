package net.peaxy.gata.intake.ingestion.worker;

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
            new WorkerProperties.LaneSettings(List.of(300, 310, 320, 400, 500, 600), 1);

    @Test
    void settingsBecomeLanesWithTheirSteps() {
        Lanes lanes = new Lanes(Lanes.of(Map.of("llm", LLM)));

        assertEquals(Set.of(300, 310, 320, 400, 500, 600), lanes.allSteps());
        assertEquals("llm", lanes.laneOf(400).orElseThrow().name());
        assertEquals(Optional.empty(), lanes.laneOf(200));
        assertEquals(1, lanes.find("llm").orElseThrow().capacity());
        assertEquals(Set.of("llm"), lanes.names());
    }

    @Test
    void aStepInTwoLanesStopsStartup() {
        Map<String, WorkerProperties.LaneSettings> settings = Map.of(
                "llm", LLM,
                "vision", new WorkerProperties.LaneSettings(List.of(300), 1));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new Lanes(Lanes.of(settings)));
        assertTrue(e.getMessage().contains("step 300"), e.getMessage());
    }

    @Test
    void theFirstAndLastStepsCannotBeLaneSteps() {
        assertThrows(IllegalArgumentException.class, () -> new Lane("llm", Set.of(100, 300), 1));
        assertThrows(IllegalArgumentException.class, () -> new Lane("llm", Set.of(600, 1000), 1));
    }

    @Test
    void aLaneNeedsStepsCapacityAndAStorableName() {
        assertThrows(IllegalArgumentException.class, () -> new Lane("llm", Set.of(), 1));
        assertThrows(IllegalArgumentException.class, () -> new Lane("llm", Set.of(300), 0));
        assertThrows(IllegalArgumentException.class, () -> new Lane("LLM lane", Set.of(300), 1));
        assertThrows(IllegalArgumentException.class, () -> new Lane("x".repeat(41), Set.of(300), 1));
    }

    @Test
    void laneStepsNoStepListUsesAreReported() {
        Lanes lanes = new Lanes(Lanes.of(Map.of("llm", new WorkerProperties.LaneSettings(List.of(300, 350), 1))));

        assertEquals(Set.of(350), lanes.unknownSteps(Set.of(100, 200, 300, 400, 1000)));
    }

    @Test
    void noLanesMeansNoLaneSteps() {
        assertTrue(Lanes.NONE.allSteps().isEmpty());
        assertTrue(Lanes.NONE.all().isEmpty());
    }

    @Test
    void stepIdsAreWrittenAsAPostgresArray() {
        assertEquals("{300,310,400}", RunRepository.array(Set.of(400, 300, 310)));
        assertEquals("{}", RunRepository.array(Set.of()));
    }
}
