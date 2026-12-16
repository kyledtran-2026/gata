package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.SectionRepository.ChunkPlace;
import net.peaxy.gata.intake.chunking.SectionRows.Row;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/**
 * The section tree of a run, and a chunk's place in it: what a retrieval application needs to
 * expand a hit to its section, its subsections (the subtree's chunk range), or a parent.
 */
@RestController
@RequestMapping("/api/v1")
public class SectionController {

    /**
     * @param ordinal  the chunk's position in its run
     * @param sections the chunk's section and the sections above it, root first; the last is the chunk's own
     */
    public record ChunkSection(UUID chunkId, UUID runId, int ordinal, List<Row> sections) {
    }

    private final SectionRepository repository;
    private final SplitWordRepository runs;

    public SectionController(SectionRepository repository, SplitWordRepository runs) {
        this.repository = repository;
        this.runs = runs;
    }

    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/sections")
    public List<Row> forRun(@PathVariable UUID runId) {
        if (!runs.runExists(runId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found");
        }
        return repository.forRun(runId);
    }

    @Access(type = ResourceType.CHUNK, param = "chunkId", level = Level.READ)
    @GetMapping("/chunks/{chunkId}/section")
    public ChunkSection forChunk(@PathVariable UUID chunkId) {
        ChunkPlace place = repository.chunkPlace(chunkId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Chunk " + chunkId + " not found"));
        return new ChunkSection(chunkId, place.runId(), place.ordinal(),
                repository.withAncestors(place.runId(), place.sectionNo()));
    }
}
