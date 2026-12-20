package net.peaxy.gata.core.search;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Which retrieval a search uses. Also the {@code mode} of a release's evaluation baseline and of a
 * feedback record's search settings, so GATA-IN and GATA-CHAT name modes alike.
 */
@Catalogued(name = "searchMode", description = "Which retrieval a search uses.")
public enum SearchMode implements CodedValue {

    VECTOR("Vector",
            "Nearest vectors in the ACTIVE embedding space."),
    KEYWORD("Keyword",
            "English full text over header and text, plus part numbers and codes by substring."),
    HYBRID("Hybrid",
            "Vector and keyword results fused by reciprocal rank: what retrieval uses unless one is measured alone.");

    private final String label;
    private final String description;

    SearchMode(String label, String description) {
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
