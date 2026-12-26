package net.peaxy.gata.core.facet;

import java.util.List;
import java.util.UUID;

/**
 * One fact about what a document covers, as search needs it. Only facets search may use are passed
 * ({@link FacetStatus#searchable()}).
 *
 * @param aliases other ways people write the value
 */
public record DocumentFacet(UUID documentId, FacetKind kind, String value, List<String> aliases) {

    public DocumentFacet {
        aliases = List.copyOf(aliases);
    }
}
