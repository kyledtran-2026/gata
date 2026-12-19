package net.peaxy.gata.intake.ingestion.step;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelServiceTest {

    @Test
    void eachModelStepHasItsService() {
        assertEquals(Optional.of(ModelService.MINERU), ModelService.of(Steps.PARSE_MINERU));
        assertEquals(Optional.of(ModelService.VISION), ModelService.of(Steps.DESCRIBE_IMAGES));
        assertEquals(Optional.of(ModelService.VISION), ModelService.of(Steps.REREAD_TABLE_PAGES));
        assertEquals(Optional.of(ModelService.CHAT), ModelService.of(Steps.EXTRACT_TABLES));
        assertEquals(Optional.of(ModelService.CHAT), ModelService.of(Steps.CONTEXT_LINES));
        assertEquals(Optional.of(ModelService.CHAT), ModelService.of(Steps.QUESTIONS));
        assertEquals(Optional.of(ModelService.EMBEDDING), ModelService.of(Steps.EMBED));
    }

    @Test
    void stepsWithoutAModelHaveNoService() {
        for (int step : new int[]{Steps.UPLOAD, Steps.PARSE_AUTHORED, Steps.CHUNK, Steps.COMPLETED}) {
            assertTrue(ModelService.of(step).isEmpty(), "step " + step);
        }
    }

    @Test
    void noStepBelongsToTwoServices() {
        Set<Integer> seen = new HashSet<>();
        for (ModelService service : ModelService.values()) {
            for (int step : service.steps()) {
                assertTrue(seen.add(step), "step " + step + " in two services");
            }
        }
    }
}
