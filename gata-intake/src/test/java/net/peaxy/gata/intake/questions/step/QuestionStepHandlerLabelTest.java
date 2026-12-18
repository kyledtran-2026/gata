package net.peaxy.gata.intake.questions.step;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.questions.step.QuestionPlan.Candidate;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuestionStepHandlerLabelTest {

    private static Candidate chunk(String header, String text) {
        return new Candidate(UUID.randomUUID(), 42, ChunkKind.TEXT, header, text, 100);
    }

    @Test
    void namesTheOrdinalHeadingAndOpening() {
        assertEquals("chunk 42 \"3.2 Hydraulic reservoir\" (\"Remove the four bolts.\")",
                QuestionStepHandler.label(chunk("3.2 Hydraulic reservoir", "Remove the\n  four bolts.")));
    }

    @Test
    void aLongHeadingKeepsItsEndAndLongTextItsStart() {
        String label = QuestionStepHandler.label(chunk("Maintenance > ".repeat(10) + "3.2 Reservoir", "word ".repeat(40)));

        assertTrue(label.contains("\"…") && label.contains("3.2 Reservoir\""), label);
        assertTrue(label.endsWith("…\")"), label);
    }

    @Test
    void leavesOutWhatIsMissing() {
        assertEquals("chunk 42 (\"Torque to 25 Nm.\")", QuestionStepHandler.label(chunk(null, "Torque to 25 Nm.")));
        assertEquals("chunk 42 \"Specs\"", QuestionStepHandler.label(chunk("Specs", " ")));
    }
}
