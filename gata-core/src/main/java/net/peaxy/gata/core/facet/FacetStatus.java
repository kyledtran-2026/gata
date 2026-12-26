package net.peaxy.gata.core.facet;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Whether a person has looked at a document facet. Search uses {@link #PROPOSED} and
 * {@link #CONFIRMED} alike, so a new document gains at once and review corrects instead of blocking.
 */
@Catalogued(name = "facetStatus", description = "Whether a person has reviewed a fact about a document.",
        columns = "gata_document_facets.status")
public enum FacetStatus implements CodedValue {

    PROPOSED("Proposed", "Written by the chat model and used by search; replaced when the document is asked about again."),
    CONFIRMED("Confirmed", "Checked or added by a person; used by search and never replaced by the model."),
    REJECTED("Rejected", "Found wrong by a person; not used by search, and not proposed again.");

    private final String label;
    private final String description;

    FacetStatus(String label, String description) {
        this.label = label;
        this.description = description;
    }

    /** Whether search uses a facet of this status. */
    public boolean searchable() {
        return this != REJECTED;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String description() {
        return description;
    }
}
