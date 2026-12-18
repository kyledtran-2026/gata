package net.peaxy.gata.intake.questions.settings;

import net.peaxy.gata.intake.chunking.ChunkKind;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Set;

/**
 * Question settings one layer sets: a document family (the {@code questions} section of an
 * extraction profile) or a project. A null value, or a kind missing from {@code perKind}, is not
 * set, and {@link QuestionSettings#resolve} takes it from the next layer down.
 *
 * <p>Checked the way the resolved settings are, so a layer that would fail at step 600 is refused
 * when it is saved. An empty {@code kinds} list is refused: it would turn questions off without
 * saying so, and {@code perChunk: 0} says it.
 *
 * @param perChunk  see {@link QuestionSettings#perChunk()}; null when not set
 * @param perKind   counts for single kinds this layer sets; empty when it sets none
 * @param kinds     see {@link QuestionSettings#kinds()}; null when not set
 * @param minTokens see {@link QuestionSettings#minTokens()}; null when not set
 */
public record QuestionOverrides(@Nullable Integer perChunk, Map<ChunkKind, Integer> perKind,
                                @Nullable Set<ChunkKind> kinds, @Nullable Integer minTokens) {

    /** A layer that sets nothing: every value comes from the layers below. */
    public static final QuestionOverrides NONE = new QuestionOverrides(null, Map.of(), null, null);

    public QuestionOverrides {
        perKind = perKind == null ? Map.of() : Map.copyOf(perKind);
        if (perChunk != null && (perChunk < 0 || perChunk > QuestionSettings.MAX_PER_CHUNK)) {
            throw new IllegalArgumentException("perChunk must be between 0 and " + QuestionSettings.MAX_PER_CHUNK);
        }
        perKind.forEach((kind, n) -> {
            if (n < 0 || n > QuestionSettings.MAX_PER_CHUNK) {
                throw new IllegalArgumentException("perKind." + kind + " must be between 0 and " + QuestionSettings.MAX_PER_CHUNK);
            }
        });
        if (kinds != null) {
            if (kinds.isEmpty()) {
                throw new IllegalArgumentException("kinds must name at least one chunk kind; set perChunk to 0 to turn questions off");
            }
            kinds = Set.copyOf(kinds);
        }
        if (minTokens != null && (minTokens < 0 || minTokens > QuestionSettings.MAX_MIN_TOKENS)) {
            throw new IllegalArgumentException("minTokens must be between 0 and " + QuestionSettings.MAX_MIN_TOKENS);
        }
    }

    /** Whether this layer sets nothing. Not named isEmpty, which JSON mappers would write as a property. */
    public boolean setsNothing() {
        return perChunk == null && perKind.isEmpty() && kinds == null && minTokens == null;
    }
}
