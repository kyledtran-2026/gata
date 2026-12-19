package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.intake.catalog.CatalogDocuments.Catalog;
import net.peaxy.gata.intake.catalog.CatalogDocuments.Tagged;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Unscoped;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;

/**
 * Every coded value GATA stores or returns, with its label and description, so a UI translates
 * any value it meets without a copy of its own.
 *
 * <pre>
 * GET /api/v1/enums           every catalogued enum, and the lookups (document types)
 * GET /api/v1/enums/{name}    one enum by catalog name, for example stepStatus
 * </pre>
 *
 * <p>Both answer with an {@code ETag} and {@code Cache-Control: max-age=3600, private}; a request
 * whose {@code If-None-Match} holds the current ETag gets 304 with no body (Spring answers it from
 * the ETag of the returned entity). 404 for an unknown name.
 */
@RestController
@RequestMapping("/api/v1/enums")
public class EnumCatalogController {

    private static final String OPEN = "The values describe the API, not a tenant's data";

    /** An hour: the catalog changes only with a new build, which a UI is reloaded for anyway. */
    private static final CacheControl CACHE = CacheControl.maxAge(Duration.ofHours(1)).cachePrivate();

    private final CatalogDocuments documents;

    public EnumCatalogController(CatalogDocuments documents) {
        this.documents = documents;
    }

    @Unscoped(level = Level.READ, reason = OPEN)
    @GetMapping
    public ResponseEntity<Catalog> all() {
        return tagged(documents.all());
    }

    @Unscoped(level = Level.READ, reason = OPEN)
    @GetMapping("/{name}")
    public ResponseEntity<CatalogEntry> one(@PathVariable String name) {
        return tagged(documents.one(name).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "No enum is named '" + name + "'; GET /api/v1/enums lists them")));
    }

    private static <T> ResponseEntity<T> tagged(Tagged<T> document) {
        return ResponseEntity.ok().eTag(document.etag()).cacheControl(CACHE).body(document.body());
    }
}
