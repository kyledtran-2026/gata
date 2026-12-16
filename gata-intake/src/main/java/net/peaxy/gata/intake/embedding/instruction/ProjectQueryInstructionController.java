package net.peaxy.gata.intake.embedding.instruction;

import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.core.embedding.QuerySpec;
import net.peaxy.gata.intake.embedding.instruction.ProjectQueryInstructionRepository.InstructionRow;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A project's query instruction: the one sentence that tells the embedding model what the
 * collection's questions are for ("…retrieve the manual passages that answer it"). Documents are
 * embedded without it, so changing it needs no re-embedding.
 *
 * <pre>
 * GET    /api/v1/projects/{projectId}/query-instruction           current, or the default when none is set
 * PUT    /api/v1/projects/{projectId}/query-instruction           {"instruction": "..."}
 * DELETE /api/v1/projects/{projectId}/query-instruction           back to the default
 * GET    /api/v1/projects/{projectId}/query-instruction/history   every instruction the project has had
 * </pre>
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/query-instruction")
public class ProjectQueryInstructionController {

    public enum Source { PROJECT, DEFAULT }

    public record InstructionRequest(String instruction) {
    }

    /**
     * @param sha256      hash of the instruction alone; releases and query logs refer to it
     * @param queryFormat what a query looks like for this project, with {@code {query}} left in, in
     *                    the ACTIVE space (or the configured one when none is registered yet)
     * @param querySha256 hash of template and instruction together ({@link QuerySpec#sha256()})
     */
    public record InstructionView(UUID projectId, Source source, String instruction, String sha256,
                                  String queryFormat, String querySha256, @Nullable Instant since) {
    }

    public record HistoryEntry(String instruction, String sha256, Instant created, @Nullable Instant retiredAt) {
    }

    private final ProjectQueryInstructionRepository repository;
    private final EmbeddingProperties props;
    private final EmbeddingSpaceService spaces;

    public ProjectQueryInstructionController(ProjectQueryInstructionRepository repository, EmbeddingProperties props,
                                             EmbeddingSpaceService spaces) {
        this.repository = repository;
        this.props = props;
        this.spaces = spaces;
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping
    public InstructionView get(@PathVariable UUID projectId) {
        requireProject(projectId);
        return view(projectId, repository.current(projectId).orElse(null));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PutMapping
    public InstructionView put(@PathVariable UUID projectId, @RequestBody InstructionRequest request) {
        requireProject(projectId);
        if (request == null || request.instruction() == null || request.instruction().isBlank()) {
            throw new IllegalArgumentException("instruction is required; DELETE returns the project to the default");
        }
        // Validates against the query format before storing: placeholders are rejected here with a
        // message instead of by the table's CHECK constraint.
        querySpec(request.instruction());
        return view(projectId, repository.replace(projectId, request.instruction()));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @DeleteMapping
    public ResponseEntity<Void> delete(@PathVariable UUID projectId) {
        requireProject(projectId);
        repository.retireCurrent(projectId);
        return ResponseEntity.noContent().build();
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/history")
    public List<HistoryEntry> history(@PathVariable UUID projectId) {
        requireProject(projectId);
        return repository.history(projectId).stream()
                .map(r -> new HistoryEntry(r.instruction(), r.sha256(), r.created(), r.retiredAt()))
                .toList();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    private InstructionView view(UUID projectId, @Nullable InstructionRow row) {
        String instruction = row == null ? props.defaultQueryInstruction() : row.instruction();
        QuerySpec spec = querySpec(instruction);
        return new InstructionView(projectId, row == null ? Source.DEFAULT : Source.PROJECT, spec.instruction(),
                QuerySpec.instructionSha256(spec.instruction()), spec.template().replace(QuerySpec.INSTRUCTION, spec.instruction()),
                spec.sha256(), row == null ? null : row.created());
    }

    /** Queries are built with the ACTIVE space's stored template, which configuration cannot change. */
    private QuerySpec querySpec(String instruction) {
        return spaces.activeSpace()
                .map(space -> space.querySpec(instruction))
                .orElseGet(() -> props.querySpec(instruction));
    }

    private void requireProject(UUID projectId) {
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
    }

}
