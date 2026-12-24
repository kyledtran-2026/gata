package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.QueryCodes;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.Ranking;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.baseline.BaselineBuildService;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.baseline.BaselineStatus;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.SearchService.QueryVectors;
import net.peaxy.gata.intake.search.SearchService.Retrieval;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Retrieval from a baseline index: the lists {@link SearchService} ranks for the live index, read from
 * one baseline level, with the query vectors the live search uses.
 */
@Component
public class BaselineSearch {

    /**
     * A document whose baseline is missing or out of date, so what the search found may lack it or show
     * old text. A comparison with the live index is only fair without gaps.
     */
    public record Gap(UUID projectId, String document, String reason) {
    }

    private final BaselineSearchRepository repository;
    private final BaselineBuildService baselines;

    public BaselineSearch(BaselineSearchRepository repository, BaselineBuildService baselines) {
        this.repository = repository;
        this.baselines = baselines;
    }

    /**
     * The documents of the projects without a current baseline of the level.
     *
     * @throws SearchException.NotBuilt when a project with documents has none of the level to search, which
     *                                  would otherwise read as "nothing found"
     */
    List<Gap> gaps(List<UUID> projects, BaselineLevel level, SearchMode mode) {
        List<Gap> gaps = new ArrayList<>();
        for (UUID project : projects) {
            gaps.addAll(gaps(baselines.status(project), level, mode));
        }
        return List.copyOf(gaps);
    }

    static List<Gap> gaps(BaselineStatus status, BaselineLevel level, SearchMode mode) {
        List<Gap> gaps = new ArrayList<>();
        boolean searchable = status.runs().isEmpty();
        for (BaselineStatus.Run run : status.runs()) {
            BaselineStatus.Level built = run.levels().get(level);
            if (!built.built()) {
                gaps.add(new Gap(status.projectId(), run.document(), run.note() == null ? "Not built" : run.note()));
                continue;
            }
            // Vectors of another space are not found; words are, whatever the space.
            searchable |= mode == SearchMode.KEYWORD || built.spaceId() != null && built.spaceId().equals(status.spaceId());
            if (built.stale()) {
                gaps.add(new Gap(status.projectId(), run.document(), built.staleReason()));
            }
        }
        if (!searchable) {
            throw new SearchException.NotBuilt(status.projectId(), level);
        }
        return gaps;
    }

    /**
     * The level's candidate lists for a query, without questions.
     *
     * @param query the query's vectors; null for KEYWORD, which embeds nothing
     */
    Retrieval retrieve(String text, List<UUID> projects, SearchMode mode, int candidates, BaselineLevel level,
                       @Nullable QueryVectors query) {
        List<String> codes = QueryCodes.of(text);
        List<Ranked> keyword = mode == SearchMode.VECTOR ? List.of()
                : repository.keyword(text, codes, projects, level, candidates);
        if (mode == SearchMode.KEYWORD || query == null) {
            return new Retrieval(null, List.of(), codes, List.of(), List.of(), keyword);
        }
        List<Ranked> content = new ArrayList<>();
        query.vectors().forEach(v ->
                content.addAll(repository.content(query.space(), v.vector(), v.projects(), level, candidates)));
        return new Retrieval(query.space(), query.instructions(), codes,
                Ranking.closest(content, Ranked::chunkId, Ranked::score, candidates), List.of(), keyword);
    }

    Map<UUID, ChunkDetail> details(Collection<UUID> chunkIds) {
        return repository.details(chunkIds);
    }
}
