package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.ingestion.settings.DocumentParseOptionsService.DocumentParseOptions;
import net.peaxy.gata.intake.mineru.ParseOverride;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * A document's own MinerU parse options: {@code ocrMode} and {@code tier}, each null when the
 * configuration decides. The answer also gives the options the next parse will send.
 *
 * <pre>
 * PUT /api/v1/documents/{documentId}/parse-options   {"ocrMode": "OCR"}
 * </pre>
 */
@RestController
@RequestMapping("/api/v1")
public class DocumentParseOptionsController {

    private final DocumentParseOptionsService service;

    public DocumentParseOptionsController(DocumentParseOptionsService service) {
        this.service = service;
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping("/documents/{documentId}/parse-options")
    public DocumentParseOptions get(@PathVariable UUID documentId) {
        return service.get(documentId);
    }

    /** Replaces the document's options; applies from the next parse (a new run, or a refresh from step 200). */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @PutMapping("/documents/{documentId}/parse-options")
    public DocumentParseOptions set(@PathVariable UUID documentId, @RequestBody ParseOverride request) {
        return service.set(documentId, request);
    }

    /** 204: the configured options apply to the document again. */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @DeleteMapping("/documents/{documentId}/parse-options")
    public ResponseEntity<Void> clear(@PathVariable UUID documentId) {
        service.clear(documentId);
        return ResponseEntity.noContent().build();
    }
}
