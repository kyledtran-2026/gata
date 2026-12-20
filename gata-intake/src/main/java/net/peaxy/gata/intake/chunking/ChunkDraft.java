package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.release.ChunkKind;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * A chunk as the chunker produces it, before it is stored. Everything gata_chunks holds except
 * the ids, the run, and what the database derives (project, document, active, full-text vector).
 *
 * @param ordinal        position in the document, from 1
 * @param sectionNo      position of the section in {@code StructuredDocument.sections()}, root 0
 * @param tokenCount     tokens of {@link #embedText()}, without the model's special tokens
 * @param pageLabels     printed labels of the pages from first to last
 * @param elementIndexes MinerU elements the chunk came from, ascending
 * @param tableId        gata_tables row of a table or drawing chunk
 */
public record ChunkDraft(int ordinal, ChunkKind kind, int sectionNo, String sectionPath, String header, String text,
                         int tokenCount, int firstPageIdx, int lastPageIdx, List<String> pageLabels,
                         List<Integer> elementIndexes, @Nullable UUID tableId) {

    public ChunkDraft {
        pageLabels = List.copyOf(pageLabels);
        elementIndexes = List.copyOf(elementIndexes);
        if (text.isBlank()) {
            throw new IllegalArgumentException("A chunk's text must not be blank");
        }
    }

    public String embedText() {
        return ChunkText.embedText(header, text);
    }

    public String embedSha256() {
        return ChunkText.embedSha256(header, text);
    }

    ChunkDraft withOrdinal(int n) {
        return new ChunkDraft(n, kind, sectionNo, sectionPath, header, text, tokenCount, firstPageIdx, lastPageIdx,
                pageLabels, elementIndexes, tableId);
    }
}
