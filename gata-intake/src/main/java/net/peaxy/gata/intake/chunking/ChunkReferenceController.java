package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.ChunkReferenceRepository.KindSummary;
import net.peaxy.gata.intake.chunking.ChunkReferenceRepository.TargetRow;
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

/** What chunk text refers to, with each target as of now, for checking step 400's references. */
@RestController
@RequestMapping("/api/v1")
public class ChunkReferenceController {

    static final int MAX_TOP = 200;

    private final ChunkReferenceRepository repository;
    private final SplitWordRepository runs;

    public ChunkReferenceController(ChunkReferenceRepository repository, SplitWordRepository runs) {
        this.repository = repository;
        this.runs = runs;
    }

    @Access(type = ResourceType.CHUNK, param = "chunkId", level = Level.READ)
    @GetMapping("/chunks/{chunkId}/references")
    public List<TargetRow> forChunk(@PathVariable UUID chunkId) {
        if (!repository.chunkExists(chunkId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Chunk " + chunkId + " not found");
        }
        return repository.forChunk(chunkId);
    }

    /** Counts per kind, resolved and not, with the labels most often left unresolved. */
    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/references")
    public List<KindSummary> forRun(@PathVariable UUID runId, @RequestParam(defaultValue = "20") int top) {
        if (!runs.runExists(runId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found");
        }
        if (top < 0 || top > MAX_TOP) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "top must be between 0 and " + MAX_TOP);
        }
        return repository.summary(runId, top);
    }
}
