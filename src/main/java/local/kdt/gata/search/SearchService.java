package local.kdt.gata.search;

import local.kdt.gata.embedding.EmbeddingProperties;
import local.kdt.gata.embedding.EmbeddingService;
import local.kdt.gata.embedding.QuerySpec;
import local.kdt.gata.embedding.instruction.ProjectQueryInstructionRepository;
import local.kdt.gata.embedding.space.EmbeddingSpace;
import local.kdt.gata.embedding.space.EmbeddingSpaceService;
import local.kdt.gata.search.ChunkSearchRepository.ChunkDetail;
import local.kdt.gata.search.ChunkSearchRepository.Ranked;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Searches active chunks of one or more projects, by vector, keyword, or both fused.
 * <p>
 * The query is embedded in the ACTIVE space with each project's own instruction: projects that
 * share an instruction share one query vector, and projects with different instructions are
 * searched with their own vector, the lists merged by distance (same space, so distances compare).
 */
@Service
public class SearchService {

    /** What a search asks for, after defaults. */
    public record Query(String text, List<UUID> projectIds, SearchMode mode, int limit) {
    }

    public record SpaceInfo(short id, String name, String fingerprint) {
        static SpaceInfo of(EmbeddingSpace space) {
            return new SpaceInfo(space.id(), space.name(), space.fingerprint());
        }
    }

    /** The instruction a project's queries were embedded with, by hash (the text is on the project). */
    public record ProjectInstruction(UUID projectId, String instructionSha256, boolean projectDefault) {
    }

    public record SearchResult(String query, SearchMode mode, int limit, @Nullable SpaceInfo space,
                               List<ProjectInstruction> instructions, List<String> codes, List<SearchHit> hits,
                               long tookMs) {
    }

    /** Both candidate lists of one query; either is empty when its retrieval did not run. */
    record Retrieval(@Nullable EmbeddingSpace space, List<ProjectInstruction> instructions, List<String> codes,
                     List<Ranked> vector, List<Ranked> keyword) {
    }

    private final ChunkSearchRepository repository;
    private final EmbeddingSpaceService spaces;
    private final EmbeddingService embeddings;
    private final EmbeddingProperties embeddingProps;
    private final ProjectQueryInstructionRepository instructions;
    private final SearchProperties props;

    public SearchService(ChunkSearchRepository repository, EmbeddingSpaceService spaces, EmbeddingService embeddings,
                         EmbeddingProperties embeddingProps, ProjectQueryInstructionRepository instructions,
                         SearchProperties props) {
        this.repository = repository;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.embeddingProps = embeddingProps;
        this.instructions = instructions;
        this.props = props;
    }

    /** Fills defaults and validates: text present, projects present and not deleted, limit in range. */
    public Query query(@Nullable String text, @Nullable List<UUID> projectIds, @Nullable SearchMode mode,
                       @Nullable Integer limit) {
        if (text == null || text.isBlank()) {
            throw new SearchException.Invalid("query is required");
        }
        if (projectIds == null || projectIds.isEmpty()) {
            throw new SearchException.Invalid("projectIds needs at least one project");
        }
        List<UUID> projects = List.copyOf(new LinkedHashSet<>(projectIds));
        for (UUID project : projects) {
            if (!instructions.projectActive(project)) {
                throw new SearchException.ProjectNotFound(project);
            }
        }
        int k = limit == null ? props.defaultLimit() : limit;
        if (k < 1 || k > props.maxLimit()) {
            throw new SearchException.Invalid("k must be between 1 and " + props.maxLimit());
        }
        return new Query(text.strip(), projects, mode == null ? SearchMode.HYBRID : mode, k);
    }

    public SearchResult search(Query query) {
        long start = System.nanoTime();
        Retrieval retrieval = retrieve(query.text(), query.projectIds(), query.mode(), candidates(query.mode(), query.limit()));
        List<Rrf.Fused> ranked = rank(query.mode(), retrieval, query.limit(), props.rrfK());
        Map<UUID, ChunkDetail> details = repository.details(ranked.stream().map(Rrf.Fused::chunkId).toList());
        return new SearchResult(query.text(), query.mode(), query.limit(),
                retrieval.space() == null ? null : SpaceInfo.of(retrieval.space()), retrieval.instructions(),
                retrieval.codes(), hits(ranked, details), (System.nanoTime() - start) / 1_000_000);
    }

    /** Candidates per retrieval: fusion needs more than the result size, a single retrieval does not. */
    int candidates(SearchMode mode, int limit) {
        return mode == SearchMode.HYBRID ? limit * props.candidates() : limit;
    }

    /**
     * Runs the retrievals the mode needs. The evaluation passes HYBRID to get both lists once and
     * scores all three modes from them.
     */
    Retrieval retrieve(String text, List<UUID> projects, SearchMode mode, int candidates) {
        List<String> codes = QueryCodes.of(text);
        if (mode == SearchMode.KEYWORD) {
            return new Retrieval(null, List.of(), codes, List.of(), repository.keyword(text, codes, projects, candidates));
        }
        // Checked before any query, so a search that cannot embed fails without work.
        EmbeddingSpace space = servedActiveSpace();
        List<Ranked> keyword = mode == SearchMode.VECTOR ? List.of()
                : repository.keyword(text, codes, projects, candidates);
        Map<String, List<UUID>> byInstruction = new LinkedHashMap<>();
        List<ProjectInstruction> used = new ArrayList<>();
        for (UUID project : projects) {
            var own = instructions.current(project);
            String instruction = own.map(ProjectQueryInstructionRepository.InstructionRow::instruction)
                    .orElse(embeddingProps.defaultQueryInstruction());
            byInstruction.computeIfAbsent(instruction, i -> new ArrayList<>()).add(project);
            used.add(new ProjectInstruction(project, QuerySpec.instructionSha256(instruction), own.isEmpty()));
        }
        List<Ranked> vector = new ArrayList<>();
        Set<UUID> seen = new LinkedHashSet<>();
        byInstruction.forEach((instruction, group) -> {
            float[] q = embeddings.embedQuery(space.querySpec(instruction), text);
            vector.addAll(repository.vector(space, q, group, candidates));
        });
        // Groups cover disjoint projects, so a chunk appears once; the merge only orders by distance.
        vector.sort(Comparator.comparingDouble(Ranked::score));
        List<Ranked> merged = vector.stream().filter(r -> seen.add(r.chunkId())).limit(candidates).toList();
        return new Retrieval(space, List.copyOf(used), codes, merged, keyword);
    }

    /** Ranks for a mode from a retrieval; scores are the mode's own (see {@link SearchHit#score()}). */
    static List<Rrf.Fused> rank(SearchMode mode, Retrieval retrieval, int limit, int rrfK) {
        List<Ranked> vector = retrieval.vector();
        List<Ranked> keyword = retrieval.keyword();
        return switch (mode) {
            case VECTOR -> single(vector, limit, true);
            case KEYWORD -> single(keyword, limit, false);
            case HYBRID -> Rrf.fuse(vector.stream().map(Ranked::chunkId).toList(),
                    keyword.stream().map(Ranked::chunkId).toList(), rrfK, limit);
        };
    }

    private static List<Rrf.Fused> single(List<Ranked> list, int limit, boolean vector) {
        List<Rrf.Fused> out = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            Ranked r = list.get(i);
            out.add(new Rrf.Fused(r.chunkId(), r.score(), vector ? i + 1 : 0, vector ? 0 : i + 1));
        }
        return out;
    }

    int rrfK() {
        return props.rrfK();
    }

    private EmbeddingSpace servedActiveSpace() {
        EmbeddingSpace active = spaces.activeSpace().orElseThrow(SearchException.NoActiveSpace::new);
        if (!active.fingerprint().equals(spaces.configuredSpec().fingerprint())) {
            throw new SearchException.SpaceNotServed(active);
        }
        return active;
    }

    static List<SearchHit> hits(List<Rrf.Fused> ranked, Map<UUID, ChunkDetail> details) {
        List<SearchHit> hits = new ArrayList<>(ranked.size());
        for (Rrf.Fused f : ranked) {
            ChunkDetail d = details.get(f.chunkId());
            if (d == null) {
                continue; // replaced by a newer run between retrieval and details
            }
            hits.add(new SearchHit(hits.size() + 1, f.score(), f.vectorRank(), f.keywordRank(), d.chunkId(),
                    d.documentId(), d.document(), d.projectId(), d.ordinal(), d.kind(), d.sectionPath(),
                    d.pageLabels(), d.header(), d.text()));
        }
        return hits;
    }
}
