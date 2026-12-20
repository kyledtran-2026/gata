package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.profile.RerunSuggestionService.Suggestions;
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
 * The completed documents of a project that would get another extraction profile on their next
 * run, for a person deciding what to refresh after the candidates changed. Reading only: the
 * refresh itself is {@code POST /runs/{runId}/refresh} or {@code POST /projects/{projectId}/refresh}
 * from the step each suggestion names.
 */
@RestController
@RequestMapping("/api/v1")
public class RerunSuggestionController {

    private final RerunSuggestionService suggestions;

    public RerunSuggestionController(RerunSuggestionService suggestions) {
        this.suggestions = suggestions;
    }

    /** One page of the project's completed documents, by file name; each takes about half a second per candidate. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/extraction-profiles/rerun-suggestions")
    public Suggestions suggest(@PathVariable UUID projectId, @RequestParam(required = false) Integer offset,
                               @RequestParam(required = false) Integer limit) {
        return suggestions.suggest(projectId, offset, limit);
    }
}
