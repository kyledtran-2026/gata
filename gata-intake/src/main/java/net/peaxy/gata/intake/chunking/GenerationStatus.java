package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * How the model's work for one item ended: a chunk in step 500 (gata_chunk_contexts.status) and step
 * 600 (gata_chunk_question_sets.status), a document in step 650 (gata_document_facet_sets.status). One
 * enum for all: the columns hold the same two values with the same meaning, and a FAILED row in any of
 * them is tried again the next time its step runs.
 */
@Catalogued(name = "generationStatus",
        description = "How the chat model's work for one item ended: a chunk's context line or questions, or a document's facets.",
        columns = {"gata_chunk_contexts.status", "gata_chunk_question_sets.status", "gata_document_facet_sets.status"})
public enum GenerationStatus implements CodedValue {

    DONE("Done",
            "The model's output is stored: the context line, the questions, or the facets."),
    FAILED("Failed",
            "The model's answer could not be used; the item is tried again the next time the step runs.");

    private final String label;
    private final String description;

    GenerationStatus(String label, String description) {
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
