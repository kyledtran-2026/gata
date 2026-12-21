package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.extraction.textlayer.TextLayerCheckService.TextLayerCheck;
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
 * MinerU's text of a document's blocks beside PDFBox's reading of the same boxes in the source PDF.
 *
 * <pre>
 * GET /api/v1/documents/{documentId}/text-layer-check?fromPage=160&amp;toPage=170&amp;verdict=SPACING&amp;limit=20
 * </pre>
 *
 * Pages are 1-based, as a PDF viewer counts them. The summary counts every block of the pages
 * checked; {@code blocks} lists up to {@code limit} of them (default 50, at most 500), filtered by
 * {@code verdict} when given. Read-only; runs in the request.
 */
@RestController
@RequestMapping("/api/v1")
public class TextLayerCheckController {

    private final TextLayerCheckService service;

    public TextLayerCheckController(TextLayerCheckService service) {
        this.service = service;
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping("/documents/{documentId}/text-layer-check")
    public TextLayerCheck check(@PathVariable UUID documentId,
                                @RequestParam(required = false) Integer fromPage,
                                @RequestParam(required = false) Integer toPage,
                                @RequestParam(required = false) String verdict,
                                @RequestParam(required = false) Integer limit) {
        return service.check(documentId, fromPage, toPage, verdict, limit);
    }
}
