package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.search.EvaluationService.EvaluationReport;
import net.peaxy.gata.intake.search.SearchService.SearchResult;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Retrieval over ingested chunks: a search to look at results, and an evaluation to score them
 * against a question set. GATA-CHAT does its own retrieval from a release; this is how GATA-IN
 * checks what it produced before it is released.
 */
@RestController
@RequestMapping("/api/v1/search")
public class SearchController {

    /**
     * @param k              number of results; default gata.search.default-limit
     * @param questionWeight weight of the generated-question list, 0 to 1; 0 searches no questions.
     *                       Default gata.search.question-weight
     * @param maxQuestions   search only questions numbered up to this, 1 to 20, to see what a release
     *                       carrying that many per chunk would find; default all
     */
    public record SearchRequest(@Nullable String query, @Nullable List<UUID> projectIds, @Nullable SearchMode mode,
                                @Nullable Integer k, @Nullable Double questionWeight, @Nullable Integer maxQuestions) {
    }

    private final SearchService search;
    private final EvaluationService evaluation;

    public SearchController(SearchService search, EvaluationService evaluation) {
        this.search = search;
        this.evaluation = evaluation;
    }

    @PostMapping
    public SearchResult search(@RequestBody SearchRequest request) {
        return search.search(search.query(request.query(), request.projectIds(), request.mode(), request.k(),
                request.questionWeight(), request.maxQuestions()));
    }

    /**
     * Takes the question set as YAML or JSON. The body is read as text and parsed here, so a YAML
     * file can be posted without a YAML message converter.
     */
    @PostMapping(path = "/evaluate", consumes = {"application/yaml", "application/x-yaml", "text/yaml",
            MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_PLAIN_VALUE})
    public EvaluationReport evaluate(@RequestBody String body) {
        return evaluation.evaluate(evaluation.parse(body));
    }
}
