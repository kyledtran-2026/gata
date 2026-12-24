package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * An index of a project's documents without GATA's enrichment, built to measure what the
 * enrichment adds (claude/baseline-search-plan.md). Never released and never searched unless a
 * request names it.
 */
@Catalogued(name = "baselineLevel",
        description = "An index without enrichment, built to measure what GATA's processing adds to retrieval.",
        columns = {"gata_baseline_chunks.level", "gata_baseline_builds.level"})
public enum BaselineLevel implements CodedValue {

    SIMPLE("Simple RAG",
            "The parser's text in fixed-size chunks with overlap, under the file name: what a typical simple RAG pipeline indexes."),
    STRUCTURE("Structure only",
            "GATA's sections, breadcrumbs, language filter and text repairs, without anything a model wrote.");

    private final String label;
    private final String description;

    BaselineLevel(String label, String description) {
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
