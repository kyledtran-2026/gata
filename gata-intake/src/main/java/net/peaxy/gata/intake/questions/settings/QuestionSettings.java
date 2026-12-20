package net.peaxy.gata.intake.questions.settings;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.core.release.ChunkKind;
import org.jspecify.annotations.Nullable;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The question settings step 600 works with: how many questions each kind of chunk gets, which kinds
 * get any, and how short a chunk may be. Every value is set; {@link #resolve} builds them from the
 * document family's {@link QuestionOverrides}, then the project's, then {@link #DEFAULT}, value by
 * value.
 *
 * <p><b>Why counts differ by kind.</b> A passage of procedure text answers many distinct questions.
 * A figure's description answers fewer (what a callout is, where a part sits, what a label reads),
 * and a table description mostly "which table lists X", since its values are in row chunks that
 * keyword search finds. Asking every kind for the same count pads the thinner ones with
 * near-duplicates, which crowd the question index, and costs chat time for nothing.
 *
 * @param perChunk  questions for a chunk of a selected kind without a count of its own; 0 turns
 *                  questions off, whatever {@code perKind} says, so one value switches the step off
 * @param perKind   counts for single kinds, overriding {@code perChunk}; 0 gives that kind none
 * @param kinds     chunk kinds that get questions. TABLE_ROWS and DRAWING are left out by default:
 *                  rows are part numbers and values that keyword and trigram search find, and
 *                  title blocks and revision tables are not asked about
 * @param minTokens chunks whose text (header excluded) has fewer tokens get none: a caption
 *                  fragment yields questions it cannot answer
 */
public record QuestionSettings(int perChunk, Map<ChunkKind, Integer> perKind, Set<ChunkKind> kinds, int minTokens) {

    /** Most questions any chunk gets: past about 15, near-duplicates start to crowd the index. */
    public static final int MAX_PER_CHUNK = 20;

    /** Longest minTokens accepted: no chunk is longer than the embedding model's input. */
    public static final int MAX_MIN_TOKENS = 8192;

    /**
     * Ten for text; five for figures and four for table descriptions, which answer fewer distinct
     * questions. A release that carries five questions per chunk loses nothing on either.
     */
    public static final QuestionSettings DEFAULT = new QuestionSettings(10,
            Map.of(ChunkKind.FIGURE, 5, ChunkKind.TABLE_DESCRIPTION, 4),
            EnumSet.of(ChunkKind.TEXT, ChunkKind.FIGURE, ChunkKind.TABLE_DESCRIPTION), 40);

    /** Which layer a resolved value came from. */
    @Catalogued(name = "questionSettingsLayer", description = "Which layer a resolved question setting came from.")
    public enum Layer implements CodedValue {

        /** The extraction profile the run recorded. */
        FAMILY("Document family",
                "The extraction profile the run recorded."),
        /** The project's question settings. */
        PROJECT("Project",
                "The project's question settings."),
        /** {@link QuestionSettings#DEFAULT}. */
        DEFAULT("Default",
                "GATA's built-in default.");

        private final String label;
        private final String description;

        Layer(String label, String description) {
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

    /**
     * Resolved settings and where each value came from, keyed "perChunk", "kinds", "minTokens", and
     * "perKind.FIGURE" for each kind any layer counts, so a step log shows why a chunk got its count.
     */
    public record Resolution(QuestionSettings settings, Map<String, Layer> sources) {
        public Resolution {
            sources = Map.copyOf(sources);
        }
    }

    public QuestionSettings {
        if (perChunk < 0 || perChunk > MAX_PER_CHUNK) {
            throw new IllegalArgumentException("perChunk must be between 0 and " + MAX_PER_CHUNK);
        }
        perKind.forEach((kind, n) -> {
            if (n == null || n < 0 || n > MAX_PER_CHUNK) {
                throw new IllegalArgumentException("perKind." + kind + " must be between 0 and " + MAX_PER_CHUNK);
            }
        });
        if (minTokens < 0 || minTokens > MAX_MIN_TOKENS) {
            throw new IllegalArgumentException("minTokens must be between 0 and " + MAX_MIN_TOKENS);
        }
        perKind = Map.copyOf(perKind);
        kinds = Set.copyOf(kinds);
    }

    /** Questions a chunk of this kind gets: 0 when questions are off or the kind is not selected. */
    public int countFor(ChunkKind kind) {
        if (perChunk == 0 || !kinds.contains(kind)) {
            return 0;
        }
        return perKind.getOrDefault(kind, perChunk);
    }

    /** Whether step 600 generates anything with these settings. */
    public boolean enabled() {
        return kinds.stream().anyMatch(k -> countFor(k) > 0);
    }

    /** The count of every selected kind, in ChunkKind order, for step details and API responses. */
    public Map<ChunkKind, Integer> counts() {
        Map<ChunkKind, Integer> out = new EnumMap<>(ChunkKind.class);
        new TreeSet<>(kinds).forEach(k -> out.put(k, countFor(k)));
        return out;
    }

    /**
     * Each value from the first layer that sets it: the document family, then the project, then
     * {@link #DEFAULT}. Per-kind counts are resolved kind by kind the same way, so a family that
     * sets only {@code TABLE_DESCRIPTION: 2} keeps the project's figure count.
     */
    public static Resolution resolve(QuestionOverrides family, QuestionOverrides project) {
        Map<String, Layer> sources = new LinkedHashMap<>();
        int perChunk = pick("perChunk", family.perChunk(), project.perChunk(), DEFAULT.perChunk, sources);
        Set<ChunkKind> kinds = pick("kinds", family.kinds(), project.kinds(), DEFAULT.kinds, sources);
        int minTokens = pick("minTokens", family.minTokens(), project.minTokens(), DEFAULT.minTokens, sources);

        Set<ChunkKind> counted = new TreeSet<>(DEFAULT.perKind.keySet());
        counted.addAll(project.perKind().keySet());
        counted.addAll(family.perKind().keySet());
        Map<ChunkKind, Integer> perKind = new EnumMap<>(ChunkKind.class);
        for (ChunkKind kind : counted) {
            Integer n = pick("perKind." + kind, family.perKind().get(kind), project.perKind().get(kind),
                    DEFAULT.perKind.get(kind), sources);
            if (n != null) {
                perKind.put(kind, n);
            }
        }
        return new Resolution(new QuestionSettings(perChunk, perKind, kinds, minTokens), sources);
    }

    private static <T> T pick(String key, @Nullable T family, @Nullable T project, T fallback, Map<String, Layer> sources) {
        if (family != null) {
            sources.put(key, Layer.FAMILY);
            return family;
        }
        if (project != null) {
            sources.put(key, Layer.PROJECT);
            return project;
        }
        sources.put(key, Layer.DEFAULT);
        return fallback;
    }
}
