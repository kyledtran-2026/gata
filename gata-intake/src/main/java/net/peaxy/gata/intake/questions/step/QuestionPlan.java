package net.peaxy.gata.intake.questions.step;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.questions.settings.QuestionSettings;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What step 600 does with a run's chunks and the question sets they already have, decided without
 * touching the database or the model, so every rule can be tested on its own. A chunk's count is
 * {@code settings.countFor(kind)}: each kind is compared with its own count.
 *
 * <p>The rules, in order:
 * <ol>
 * <li><b>Selection.</b> A chunk gets questions when its kind's count is above 0 and its text
 *     (header excluded) has at least {@code minTokens} tokens. A set of a chunk no longer selected
 *     is deleted.</li>
 * <li><b>Redo.</b> A selected chunk's set is deleted and made again when it FAILED (failed sets are
 *     always retried, as image and table descriptions are), when the refresh says so (STALE: other
 *     model or prompt version; ALL: written before the refresh), or when it was asked for fewer
 *     questions than its kind's count now asks.</li>
 * <li><b>Trim.</b> A DONE set asked for more than its kind's count keeps its first that-many
 *     questions, the most likely ones, without a model call.</li>
 * <li><b>Missing.</b> Selected chunks without a set after the above: reused from an earlier run
 *     where possible, else generated.</li>
 * </ol>
 *
 * @param selected chunks that get questions, in document order
 * @param delete   sets to delete: of unselected chunks and of chunks to redo
 * @param trim     DONE sets to cut, each with the count it keeps
 * @param missing  selected chunks that need a set, in document order
 */
record QuestionPlan(List<Candidate> selected, Set<UUID> delete, Map<UUID, Integer> trim, List<Candidate> missing,
                    Counts counts) {

    /** A chunk of the run, with the tokens of its text alone. */
    record Candidate(UUID chunkId, int ordinal, ChunkKind kind, String header, String text, int textTokens) {
    }

    /** What the run already has for a chunk. */
    record StoredSet(UUID chunkId, GenerationStatus status, int requested, String model, String promptVersion,
                     @Nullable Instant created) {

        /** The set holds questions; a FAILED one is always made again. */
        boolean done() {
            return status == GenerationStatus.DONE;
        }
    }

    /**
     * Why chunks and sets ended up where they did, for the step log.
     *
     * @param skippedKind chunks of a kind whose count is 0 (not selected, or set to 0)
     * @param kept        sets that stay as they are, untrimmed
     */
    record Counts(int chunks, int selected, int skippedKind, int skippedShort, int unselectedDeleted,
                  int failedRedone, int refreshRedone, int tooFewRedone, int trimmed, int kept) {
    }

    static QuestionPlan of(List<Candidate> chunks, Map<UUID, StoredSet> sets, QuestionSettings settings,
                           Refresh refresh, String model, String promptVersion) {
        List<Candidate> selected = new ArrayList<>();
        Set<UUID> delete = new HashSet<>();
        Map<UUID, Integer> trim = new HashMap<>();
        List<Candidate> missing = new ArrayList<>();
        int skippedKind = 0, skippedShort = 0, unselected = 0, failed = 0, refreshed = 0, tooFew = 0, kept = 0;

        for (Candidate c : chunks) {
            StoredSet set = sets.get(c.chunkId());
            int count = settings.countFor(c.kind());
            boolean longEnough = c.textTokens() >= settings.minTokens();
            if (count == 0 || !longEnough) {
                if (count == 0) {
                    skippedKind++;
                } else {
                    skippedShort++;
                }
                if (set != null) {
                    delete.add(c.chunkId());
                    unselected++;
                }
                continue;
            }
            selected.add(c);
            if (set == null) {
                missing.add(c);
            } else if (!set.done()) {
                delete.add(c.chunkId());
                missing.add(c);
                failed++;
            } else if (refresh.redo(set.model(), set.promptVersion(), set.created(), model, promptVersion)) {
                delete.add(c.chunkId());
                missing.add(c);
                refreshed++;
            } else if (set.requested() < count) {
                delete.add(c.chunkId());
                missing.add(c);
                tooFew++;
            } else if (set.requested() > count) {
                trim.put(c.chunkId(), count);
            } else {
                kept++;
            }
        }
        return new QuestionPlan(List.copyOf(selected), Set.copyOf(delete), Map.copyOf(trim), List.copyOf(missing),
                new Counts(chunks.size(), selected.size(), skippedKind, skippedShort, unselected, failed, refreshed,
                        tooFew, trim.size(), kept));
    }
}
