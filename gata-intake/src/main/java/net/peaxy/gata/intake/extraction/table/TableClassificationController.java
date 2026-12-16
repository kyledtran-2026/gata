package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.TableClassificationService.DocumentResult;
import net.peaxy.gata.intake.extraction.table.TableClassificationService.ProjectResult;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Table classification previews: what kind each table of a parsed document is, and what it would
 * take to extract the pages MinerU left without rows. Read only; nothing is stored.
 */
@RestController
@RequestMapping("/api/v1")
public class TableClassificationController {

    private final TableClassificationService service;

    public TableClassificationController(TableClassificationService service) {
        this.service = service;
    }

    /** Every table of the document with its category, reasons, and parts; with probe, how each missing page can be read. */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping("/documents/{documentId}/table-classification")
    public DocumentResult document(@PathVariable UUID documentId,
                                   @RequestParam(defaultValue = "false") boolean probe) {
        return service.document(documentId, probe);
    }

    /** Totals per document and for the sample of the project's parsed documents (default 10, at most 50). */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/table-classification")
    public ProjectResult project(@PathVariable UUID projectId, @RequestParam(required = false) Integer sample,
                                 @RequestParam(defaultValue = "false") boolean probe) {
        return service.project(projectId, sample, probe);
    }
}
