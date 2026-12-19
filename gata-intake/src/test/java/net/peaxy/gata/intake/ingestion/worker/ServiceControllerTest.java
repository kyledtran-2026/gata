package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.ModelService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServiceControllerTest {

    @Test
    void aServiceNameIsReadInAnyLetterCase() {
        assertEquals(ModelService.CHAT, ServiceController.parse("chat"));
        assertEquals(ModelService.MINERU, ServiceController.parse(" MinerU "));
        assertEquals(ModelService.EMBEDDING, ServiceController.parse("EMBEDDING"));
    }

    @Test
    void anUnknownServiceIsNotFound() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> ServiceController.parse("ocr"));
        assertEquals(HttpStatus.NOT_FOUND, e.getStatusCode());
    }
}
