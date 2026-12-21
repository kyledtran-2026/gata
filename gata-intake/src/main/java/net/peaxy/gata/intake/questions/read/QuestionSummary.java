package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What one run of a document holds in questions, read before exporting them: how many there are,
 * of which kinds, and which models and prompt versions wrote them. A document refreshed part way
 * shows here as two prompt versions.
 *
 * @param activeRun           whether the run is the document's active run
 * @param chunks              every chunk of the run, with questions or not
 * @param chunksWithQuestions chunks whose set is DONE
 * @param questions           questions stored for the run
 * @param failedSets          chunks whose set is FAILED: asked for and not usable, so without questions
 * @param byKind              per chunk kind present in the run, in the enum's order
 * @param byQuestionNo        questions per question number, ascending; shows how many chunks have a 10th question
 * @param models              DONE sets per model and prompt version, the most sets first
 */
public record QuestionSummary(UUID documentId, UUID runId, boolean activeRun, int chunks, int chunksWithQuestions,
                              int questions, int failedSets, Map<ChunkKind, KindCount> byKind,
                              Map<Integer, Integer> byQuestionNo, List<ModelCount> models) {

    public QuestionSummary {
        // Copied into ordered maps: Map.copyOf would lose the order the fields promise. putAll rather
        // than the EnumMap(Map) constructor, which refuses an empty map that is not an EnumMap.
        EnumMap<ChunkKind, KindCount> kinds = new EnumMap<>(ChunkKind.class);
        kinds.putAll(byKind);
        byKind = Collections.unmodifiableMap(kinds);
        byQuestionNo = Collections.unmodifiableMap(new TreeMap<>(byQuestionNo));
        models = List.copyOf(models);
    }

    /** One kind's share of the run. */
    public record KindCount(int chunks, int chunksWithQuestions, int questions, int failedSets) {
    }

    /** DONE sets one model wrote with one prompt version. */
    public record ModelCount(String model, String promptVersion, int sets) {
    }
}
