package net.peaxy.gata.core.facet;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The documents a query points to, and why.
 *
 * @param documents empty when the query names no equipment, or names equipment that more than half of
 *                  the searched documents cover; the search then runs without a scope
 * @param matches   what was recognized, also when it did not lead to a scope
 */
public record FacetScope(Set<UUID> documents, List<Match> matches) {

    public static final FacetScope NONE = new FacetScope(Set.of(), List.of());

    /**
     * A facet the query names.
     *
     * @param matchedText the words of the query
     * @param documents   the documents that have the facet
     */
    public record Match(FacetKind kind, String value, String matchedText, Set<UUID> documents) {

        public Match {
            documents = Set.copyOf(documents);
        }
    }

    public FacetScope {
        documents = Set.copyOf(documents);
        matches = List.copyOf(matches);
    }

    public boolean isEmpty() {
        return documents.isEmpty();
    }
}
