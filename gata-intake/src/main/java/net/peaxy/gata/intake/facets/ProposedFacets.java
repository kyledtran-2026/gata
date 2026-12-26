package net.peaxy.gata.intake.facets;

import org.jspecify.annotations.Nullable;

import java.util.List;

/** The JSON shape the model returns ({@link FacetPrompt#SCHEMA}); an empty list is a valid answer. */
public record ProposedFacets(List<Item> facets) {

    /** One facet as the model wrote it, unchecked. The kind is text, so an unknown one is refused, not an error. */
    public record Item(@Nullable String evidence, @Nullable String facet, @Nullable String value) {
    }

    public ProposedFacets {
        facets = facets == null ? List.of() : facets.stream().filter(java.util.Objects::nonNull).toList();
    }
}
