package net.peaxy.gata.intake.ingestion.step;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * The stage of the pipeline a {@link Step} belongs to. Step ids are numbered by phase (the hundreds
 * digit), with gaps, so a step can go between two others or start a new phase without renumbering;
 * this enum is that grouping as a value, so code asks {@code step.phase()} instead of dividing ids.
 */
@Catalogued(name = "phase", description = "The stage of the pipeline a step belongs to.")
public enum Phase implements CodedValue {

    INTAKE("Intake", "The file is stored and registered."),
    PARSING("Parsing", "The file becomes a content list: MinerU, or the converter for authored files."),
    ENRICHMENT("Enrichment", "What chunks are made from is described: images, table pages, tables."),
    CHUNKING("Chunking", "The document is split into retrieval chunks."),
    POST_CHUNKING("Chunk enrichment", "Chunks get context lines and hypothetical questions."),
    INDEXING("Indexing", "Chunks and questions are embedded."),
    DONE("Done", "The run is complete.");

    private final String label;
    private final String description;

    Phase(String label, String description) {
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
