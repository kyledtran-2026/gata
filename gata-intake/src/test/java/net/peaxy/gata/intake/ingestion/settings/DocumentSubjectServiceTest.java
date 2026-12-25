package net.peaxy.gata.intake.ingestion.settings;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DocumentSubjectServiceTest {

    @Test
    void aSubjectIsOneCleanLine() {
        assertEquals("Peterbilt Model 520", DocumentSubjectService.clean("  Peterbilt\n Model   520 "));
        assertEquals(200, DocumentSubjectService.clean("x".repeat(200)).length());
    }

    @Test
    void blankAndTooLongAreRefused() {
        for (String refused : new String[]{null, "", "  \n", "x".repeat(201)}) {
            assertEquals(400, assertThrows(ResponseStatusException.class, () -> DocumentSubjectService.clean(refused))
                    .getStatusCode().value());
        }
    }
}
