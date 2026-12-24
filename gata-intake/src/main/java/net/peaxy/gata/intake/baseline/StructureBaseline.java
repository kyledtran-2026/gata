package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.chunking.ChunkSettings;
import net.peaxy.gata.intake.chunking.ChunkSources;
import net.peaxy.gata.intake.chunking.Chunker;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;

import java.util.List;

/**
 * Chunks a document with step 400's own chunker and nothing a model wrote
 * ({@link BaselineLevel#STRUCTURE}).
 *
 * <p>The chunker gets no stored tables and no image descriptions ({@link ChunkSources#NONE}), so a
 * table is the parser's grid in the text and a figure is its caption. The caller builds the
 * structure as step 400 does (step 205's text, the run's extraction profile, its language filter),
 * with the repair inputs of {@link ReviewedRepairInputs}, which leave out the chat model's decisions.
 *
 * <p>The live index then differs from this one by model output alone, whatever changes in the
 * chunker, because both are built by the same code.
 */
public final class StructureBaseline {

    /** The chunker's version: a change to its rules makes a stored build stale. */
    public static final String VERSION = Chunker.VERSION;

    private StructureBaseline() {
    }

    /**
     * @param documentLine first line of every header, as step 400 writes it
     * @param settings     the run's extraction profile within the model's budget, as in step 400
     */
    public static List<BaselineDraft> chunk(StructuredDocument doc, String documentLine, ChunkSettings settings,
                                            TokenCounter tokens) {
        return Chunker.chunk(doc, documentLine, ChunkSources.NONE, settings, tokens).stream()
                .map(BaselineDraft::of)
                .toList();
    }
}
