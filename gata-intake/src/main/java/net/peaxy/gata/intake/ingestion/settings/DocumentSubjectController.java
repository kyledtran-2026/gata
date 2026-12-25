package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.ingestion.settings.DocumentSubjectService.DocumentSubject;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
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
 * What a document covers, for documents whose title and file name do not say it. It leads the header
 * of every chunk of the document.
 *
 * <pre>
 * PUT /api/v1/documents/{documentId}/subject   {"subject": "Peterbilt Model 520"}
 * </pre>
 */
@RestController
@RequestMapping("/api/v1")
public class DocumentSubjectController {

    public record SubjectRequest(@Nullable String subject) {
    }

    private final DocumentSubjectService service;

    public DocumentSubjectController(DocumentSubjectService service) {
        this.service = service;
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping("/documents/{documentId}/subject")
    public DocumentSubject get(@PathVariable UUID documentId) {
        return service.get(documentId);
    }

    /** Applies the next time step 400 runs for the document (a new run, or a refresh from step 400 or earlier). */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @PutMapping("/documents/{documentId}/subject")
    public DocumentSubject set(@PathVariable UUID documentId, @RequestBody SubjectRequest request) {
        return service.set(documentId, request.subject());
    }

    /** 204: the document is named by its printed id and title, or its file name, again. */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @DeleteMapping("/documents/{documentId}/subject")
    public ResponseEntity<Void> clear(@PathVariable UUID documentId) {
        service.clear(documentId);
        return ResponseEntity.noContent().build();
    }
}
