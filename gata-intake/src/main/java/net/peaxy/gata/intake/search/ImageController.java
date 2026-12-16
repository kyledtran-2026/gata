package net.peaxy.gata.intake.search;

import net.peaxy.gata.intake.common.util.ContentTypeUtil;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ImageFile;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

import java.io.InputStream;
import java.util.UUID;

/**
 * The file of an image that search results link to ({@link ChunkImage#href()}).
 * <p>
 * Streamed from the object store, never buffered: a scanned foldout can be several megabytes.
 * The ETag is the image row's id and last update, so a client revalidates cheaply and still sees
 * a new file when a refresh of the run replaces it (the row keeps its id, its key and update time
 * change).
 */
@RestController
@RequestMapping("/api/v1/images")
public class ImageController {

    private final ChunkSearchRepository repository;
    private final ObjectStoreService store;

    public ImageController(ChunkSearchRepository repository, ObjectStoreService store) {
        this.repository = repository;
        this.store = store;
    }

    @Access(type = ResourceType.IMAGE, param = "id", level = Level.READ)
    @GetMapping("/{id}")
    public ResponseEntity<InputStreamResource> image(@PathVariable UUID id, WebRequest request) {
        ImageFile file = repository.imageFile(id).orElseThrow(() -> new SearchException.ImageNotFound(id));
        String etag = "\"" + id + "-" + file.updated().toEpochMilli() + "\"";
        if (request.checkNotModified(etag)) {
            return null; // Spring has already set 304
        }
        InputStream in;
        try {
            in = store.open(file.imageKey());
        } catch (ObjectNotFoundException e) {
            // The row outlived its file (a MinerU output deleted by hand): the same answer as no row.
            throw new SearchException.ImageNotFound(id);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(ContentTypeUtil.fromFilename(file.imageKey())))
                .cacheControl(CacheControl.noCache().cachePrivate())
                .eTag(etag)
                .body(new InputStreamResource(in));
    }
}
