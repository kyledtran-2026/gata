package net.peaxy.gata.core.facet;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What a document facet says about the document it belongs to.
 *
 * <p>In core because GATA-CHAT has to choose the same documents for a query as GATA-IN's evaluation
 * did, or the scores of a release would not hold there.
 */
@Catalogued(name = "facetKind", description = "What a fact about a whole document says.",
        columns = "gata_document_facets.facet")
public enum FacetKind implements CodedValue {

    MAKE("Make", "The manufacturer of the equipment the document covers, such as Peterbilt."),
    MODEL("Model", "A model the document covers, such as 520 or T680."),
    COMPONENT("Component", "A named product the document covers, such as PACCAR PX-9; never a class such as engine."),
    YEAR("Year", "A model year or edition the document is for."),
    DOC_TYPE("Document type", "What kind of document it is, such as Operator's Manual.");

    private final String label;
    private final String description;

    FacetKind(String label, String description) {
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
