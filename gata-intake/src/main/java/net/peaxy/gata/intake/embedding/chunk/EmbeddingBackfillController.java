package net.peaxy.gata.intake.embedding.chunk;

import net.peaxy.gata.intake.security.access.PlatformOnly;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/v1/embedding-spaces/{id}/backfill}: embeds every active chunk that has no vector
 * in the space. Answers when done, with what it stored; errors are problem details from
 * EmbeddingSpaceExceptionHandler (409 when another backfill runs or the space is another model's,
 * 502 when the server fails the canary check, 503 when it is down). Platform keys only: it embeds
 * every customer's chunks.
 */
@RestController
@RequestMapping("/api/v1/embedding-spaces")
public class EmbeddingBackfillController {

    private final EmbeddingBackfillService backfill;

    public EmbeddingBackfillController(EmbeddingBackfillService backfill) {
        this.backfill = backfill;
    }

    @PlatformOnly
    @PostMapping("/{id}/backfill")
    public EmbeddingBackfillService.Result backfill(@PathVariable short id) {
        return backfill.backfill(id);
    }
}
