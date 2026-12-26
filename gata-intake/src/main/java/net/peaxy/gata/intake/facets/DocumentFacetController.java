package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.facet.FacetKind;
import net.peaxy.gata.core.facet.FacetStatus;
import net.peaxy.gata.intake.facets.DocumentFacetRepository.FacetRow;
import net.peaxy.gata.intake.facets.DocumentFacetService.AddRequest;
import net.peaxy.gata.intake.facets.DocumentFacetService.DocumentFacets;
import net.peaxy.gata.intake.facets.DocumentFacetService.UpdateRequest;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * What each document covers, for review.
 *
 * <pre>
 * GET  /api/v1/projects/{projectId}/facets?status=PROPOSED&amp;facet=MODEL
 * GET  /api/v1/documents/{documentId}/facets
 * POST /api/v1/documents/{documentId}/facets             {"facet": "MODEL", "value": "348"}
 * PUT  /api/v1/documents/{documentId}/facets/{facetId}   {"status": "REJECTED"}
 * </pre>
 *
 * There is no DELETE: a deleted proposal would come back at the next run, a rejected one does not.
 */
@RestController
@RequestMapping("/api/v1")
public class DocumentFacetController {

    private final DocumentFacetService service;

    public DocumentFacetController(DocumentFacetService service) {
        this.service = service;
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/facets")
    public List<DocumentFacets> forProject(@PathVariable UUID projectId,
                                           @RequestParam(required = false) @Nullable FacetStatus status,
                                           @RequestParam(required = false) @Nullable FacetKind facet) {
        return service.forProject(projectId, status, facet);
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping("/documents/{documentId}/facets")
    public DocumentFacets forDocument(@PathVariable UUID documentId) {
        return service.forDocument(documentId);
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @PostMapping("/documents/{documentId}/facets")
    public FacetRow add(@PathVariable UUID documentId, @RequestBody AddRequest request) {
        return service.add(documentId, request);
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @PutMapping("/documents/{documentId}/facets/{facetId}")
    public FacetRow update(@PathVariable UUID documentId, @PathVariable UUID facetId, @RequestBody UpdateRequest request) {
        return service.update(documentId, facetId, request);
    }
}
