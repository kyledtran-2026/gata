package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.GarbledWordRepository.DocumentRow;
import net.peaxy.gata.intake.chunking.GarbledWordRepository.RunRow;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/**
 * The garbled-text report of step 400: per run, the words of texts no repair made readable with the
 * dictionary's suggestions; per project, the documents ranked by how much garble they hold. Nothing
 * here changes text: the report decides which documents get an OCR parse override, and shows how
 * often a suggestion would have been right.
 */
@RestController
@RequestMapping("/api/v1")
public class GarbledWordController {

    static final int MAX_TOP = 5000;

    private final GarbledWordRepository repository;

    public GarbledWordController(GarbledWordRepository repository) {
        this.repository = repository;
    }

    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/garbled")
    public List<RunRow> forRun(@PathVariable UUID runId, @RequestParam(defaultValue = "200") int top) {
        if (!repository.runExists(runId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found");
        }
        if (top < 1 || top > MAX_TOP) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "top must be 1 to " + MAX_TOP);
        }
        return repository.forRun(runId, top);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/garbled-documents")
    public List<DocumentRow> documents(@PathVariable UUID projectId) {
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
        return repository.documents(projectId);
    }
}
