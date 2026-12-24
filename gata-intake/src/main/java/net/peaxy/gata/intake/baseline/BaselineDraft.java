package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.chunking.ChunkDraft;
import net.peaxy.gata.intake.chunking.ChunkText;

import java.util.List;

/**
 * A baseline chunk before it is stored: what gata_baseline_chunks holds except the ids, the run,
 * the level, and what the database derives.
 *
 * <p>There is no kind: every baseline chunk is running text. The other kinds of gata_chunks (table
 * descriptions and rows, drawings, figures) are made from what steps 300 to 320 stored.
 *
 * @param ordinal        position in the document, from 1
 * @param sectionPath    the section's breadcrumb; empty for {@link BaselineLevel#SIMPLE}, which has no sections
 * @param tokenCount     tokens of {@link #embedText()}, without the model's special tokens
 * @param pageLabels     printed labels of the pages from first to last. Only for grading an
 *                       evaluation: they are neither embedded nor searched
 * @param elementIndexes MinerU elements the chunk came from, ascending
 */
public record BaselineDraft(int ordinal, String sectionPath, String header, String text, int tokenCount,
                            int firstPageIdx, int lastPageIdx, List<String> pageLabels, List<Integer> elementIndexes) {

    public BaselineDraft {
        pageLabels = List.copyOf(pageLabels);
        elementIndexes = List.copyOf(elementIndexes);
        if (text.isBlank()) {
            throw new IllegalArgumentException("A baseline chunk's text must not be blank");
        }
    }

    /**
     * A chunk of step 400's chunker as a baseline chunk.
     *
     * @throws IllegalArgumentException for any kind but TEXT: such a chunk is made from stored model
     *                                  output, and storing it would credit that output to the structure
     */
    static BaselineDraft of(ChunkDraft c) {
        if (c.kind() != ChunkKind.TEXT) {
            throw new IllegalArgumentException("Chunk " + c.ordinal() + " is " + c.kind()
                    + "; a baseline holds TEXT chunks only");
        }
        return new BaselineDraft(c.ordinal(), c.sectionPath(), c.header(), c.text(), c.tokenCount(), c.firstPageIdx(),
                c.lastPageIdx(), c.pageLabels(), c.elementIndexes());
    }

    public String embedText() {
        return ChunkText.embedText(header, text);
    }

    public String embedSha256() {
        return ChunkText.embedSha256(header, text);
    }
}
