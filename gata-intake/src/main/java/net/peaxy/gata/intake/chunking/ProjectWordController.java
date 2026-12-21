package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.ProjectWordRepository.WordRow;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Words a project adds to the spelling dictionary: names and terms the dictionary lacks
 * ("Peterbilt", "stator"), so the text repairs can join a letter-spaced "Pe te rb il t".
 *
 * <p>Words take effect the next time step 400 runs for a document, for example with
 * {@code POST /projects/{projectId}/refresh?fromStep=chunk&mode=STALE}.
 */
@RestController
@RequestMapping("/api/v1")
public class ProjectWordController {

    /** @param note why the word was added; optional */
    public record WordRequest(@Nullable String note) {
    }

    private final ProjectWordService words;

    public ProjectWordController(ProjectWordService words) {
        this.words = words;
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/words")
    public List<WordRow> words(@PathVariable UUID projectId) {
        return words.words(projectId);
    }

    /** Adds a word in any case ("Peterbilt" is stored as "peterbilt"); again replaces its note. The body is optional. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PutMapping("/projects/{projectId}/words/{word}")
    public WordRow add(@PathVariable UUID projectId, @PathVariable String word,
                       @RequestBody(required = false) @Nullable WordRequest request) {
        return words.add(projectId, word, request == null ? null : request.note());
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @DeleteMapping("/projects/{projectId}/words/{word}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID projectId, @PathVariable String word) {
        words.delete(projectId, word);
    }
}
