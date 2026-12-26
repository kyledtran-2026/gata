package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Who wrote the value of a document facet (gata_document_facets.source). */
@Catalogued(name = "facetSource", description = "Who wrote the value of a fact about a document.",
        columns = "gata_document_facets.source")
public enum FacetSource implements CodedValue {

    MODEL("Model", "The chat model's value, with the text it was read from; a person may have confirmed or rejected it."),
    REVIEWER("Reviewer", "A person's value.");

    private final String label;
    private final String description;

    FacetSource(String label, String description) {
        this.label = label;
        this.description = description;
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
