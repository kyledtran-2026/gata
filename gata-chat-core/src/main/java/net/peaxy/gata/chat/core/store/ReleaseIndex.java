package net.peaxy.gata.chat.core.store;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.core.release.ChunkRecord;
import net.peaxy.gata.core.release.DocumentRecord;
import net.peaxy.gata.core.release.ImageRecord;
import net.peaxy.gata.core.release.SectionRecord;
import net.peaxy.gata.core.search.Ranked;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * One loaded release: the three candidate lists {@code Ranking} fuses, and the records to show for
 * the chunks it picks.
 *
 * <p>Safe for concurrent use, so the three lists can be fetched at the same time. Lookups take many
 * keys at once, because a result page needs the records of all its hits. Keys that are not in the
 * release are absent from the result. Every method throws {@link ChatException.NotFound} when the
 * release has been removed since this object was obtained.
 */
public interface ReleaseIndex {

    LoadedRelease release();

    // ---------------------------------------------------------------- candidates

    /**
     * Chunks by the cosine distance of their content vector to the query, closest first.
     *
     * @param query a vector of the release's embedding space
     */
    List<Ranked> content(float[] query, int limit);

    /**
     * Chunks by the cosine distance of their closest question to the query, closest first, each chunk
     * once. Can return fewer than {@code limit} chunks when many of the nearest questions belong to
     * the same ones.
     *
     * @param maxQuestions only questions numbered up to this are searched
     */
    List<QuestionHit> questions(float[] query, int maxQuestions, int limit);

    /**
     * Chunks that contain the words of the query or one of its codes, best first; a higher score is
     * better. Words match whole words of the embedded text. Codes match anywhere in the chunk's text,
     * ignoring case, and every code found outweighs any match on words alone.
     *
     * @param codes part numbers and codes in the query, from {@code QueryCodes}
     */
    List<Ranked> keywords(String query, List<String> codes, int limit);

    // ---------------------------------------------------------------- records

    Map<UUID, ChunkRecord> chunks(Collection<UUID> chunkIds);

    /**
     * A run of a document's chunks in reading order, both ends included: the neighbors of a hit, or
     * a section or subtree by its ordinals.
     */
    List<ChunkRecord> passage(UUID documentId, int firstOrdinal, int lastOrdinal);

    Map<SectionKey, SectionRecord> sections(Collection<SectionKey> keys);

    Map<UUID, DocumentRecord> documents(Collection<UUID> documentIds);

    /** Images by chunk, in position order; chunks without images are absent. */
    Map<UUID, List<LinkedImage>> images(Collection<UUID> chunkIds);

    Optional<ImageRecord> image(UUID imageId);
}
