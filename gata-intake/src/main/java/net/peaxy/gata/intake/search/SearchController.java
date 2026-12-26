package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.search.EvaluationService.EvaluationReport;
import net.peaxy.gata.intake.search.SearchService.SearchResult;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.access.Unscoped;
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
 *
 * <p>Both name their projects in the body, so both are {@link Unscoped}: every project id is
 * checked with {@link AccessGuard#requireProjects} before anything is searched. The check comes
 * before {@link SearchService#query} so that another customer's project is the same 404 as one
 * that does not exist, and an empty list still reaches query's 400.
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
     * @param corpus         the index to search; default ENRICHED, the live one. SIMPLE and STRUCTURE are
     *                       the project's baselines, which have no questions, so the two settings above do
     *                       not apply to them, nor do the four below
     * @param facetWeight    weight of the lists read within the documents the query names, 0 to 2; 0 uses
     *                       no facets. Default gata.search.facet-weight
     * @param rerank         whether the reranker orders the first candidates; default whether one is
     *                       configured. Asking for one that is not is an error
     * @param glossary       whether keyword search matches an abbreviation and its long form as one; default
     *                       gata.search.glossary
     * @param mergeDuplicates whether passages with the same text are shown once; default
     *                       gata.search.merge-duplicates
     */
    public record SearchRequest(@Nullable String query, @Nullable List<UUID> projectIds, @Nullable SearchMode mode,
                                @Nullable Integer k, @Nullable Double questionWeight, @Nullable Integer maxQuestions,
                                @Nullable Corpus corpus, @Nullable Double facetWeight, @Nullable Boolean rerank,
                                @Nullable Boolean glossary, @Nullable Boolean mergeDuplicates) {
    }

    private final SearchService search;
    private final EvaluationService evaluation;
    private final AccessGuard access;

    public SearchController(SearchService search, EvaluationService evaluation, AccessGuard access) {
        this.search = search;
        this.evaluation = evaluation;
        this.access = access;
    }

    @Unscoped(level = Level.READ, reason = "every project id in the body is checked with AccessGuard.requireProjects")
    @PostMapping
    public SearchResult search(@RequestBody SearchRequest request) {
        access.requireProjects(request.projectIds() == null ? List.of() : request.projectIds(), Level.READ);
        return search.search(search.query(request.query(), request.projectIds(), request.mode(), request.k(),
                request.questionWeight(), request.maxQuestions(), new SearchService.Options(request.facetWeight(), request.rerank(),
                request.glossary(), request.mergeDuplicates())), request.corpus());
    }

    /**
     * Takes the question set as YAML or JSON. The body is read as text and parsed here, so a YAML
     * file can be posted without a YAML message converter. Parsing runs before the check because
     * the projects are only known from the parsed set; it reads nothing from the database.
     */
    @Unscoped(level = Level.READ, reason = "every project id of the parsed set is checked with AccessGuard.requireProjects")
    @PostMapping(path = "/evaluate", consumes = {"application/yaml", "application/x-yaml", "text/yaml",
            MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_PLAIN_VALUE})
    public EvaluationReport evaluate(@RequestBody String body) {
        var set = evaluation.parse(body);
        access.requireProjects(set.projects() == null ? List.of() : set.projects(), Level.READ);
        return evaluation.evaluate(set);
    }
}
