package net.peaxy.gata.core.release;

import java.util.List;
import java.util.UUID;

/**
 * A line of {@code data/chunks.ndjson}. Line <i>i</i> has vector <i>i</i> of
 * {@code vectors/content.f16}.
 *
 * @param id             the chunk's id in this release; use {@link #key()} to refer to it across releases
 * @param header         document line and breadcrumb; shown once per group of results
 * @param text           the content; shown alone
 * @param tokenCount     tokens of the embedded text in the release's space
 * @param pageLabels     printed labels of the chunk's pages
 * @param embedSha256    SHA-256 of {@link #embedText()}; finds the same passage after a re-chunk
 */
public record ChunkRecord(UUID id, UUID documentId, int documentVersion, int ordinal, ChunkKind kind,
                          int sectionNo, String sectionPath, String header, String text, int tokenCount,
                          int firstPageIdx, int lastPageIdx, List<String> pageLabels, String embedSha256) {

    public ChunkRecord {
        Require.nonNull(id, "id");
        Require.nonNull(documentId, "documentId");
        Require.positive(documentVersion, "documentVersion");
        Require.positive(ordinal, "ordinal");
        Require.nonNull(kind, "kind");
        Require.nonNegative(sectionNo, "sectionNo");
        Require.present(sectionPath, "sectionPath");
        Require.present(header, "header");
        Require.text(text, "text");
        Require.positive(tokenCount, "tokenCount");
        Require.pages(firstPageIdx, lastPageIdx, "Chunk");
        pageLabels = Require.list(pageLabels);
        Require.sha256(embedSha256, "embedSha256");
    }

    public ChunkKey key() {
        return new ChunkKey(documentId, documentVersion, ordinal);
    }

    /** What was embedded, and what a keyword index is built from. */
    public String embedText() {
        return EmbedText.of(header, text);
    }

    /** Whether {@link #embedSha256} is the hash of this header and text; checked by the validator. */
    public boolean hashMatches() {
        return EmbedText.sha256(header, text).equals(embedSha256);
    }
}
