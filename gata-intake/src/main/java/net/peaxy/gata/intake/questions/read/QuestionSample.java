package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;

import java.util.List;
import java.util.UUID;

/**
 * A sample of a project's questions with everything that made it, so the response alone is enough
 * to draw the same sample again.
 *
 * @param seed      the seed used: the request's, or the one the server picked
 * @param n         the questions asked for; {@code returned} is less when the project has fewer
 * @param kinds     the kinds drawn from; empty means every kind
 * @param documentIds the documents drawn from; empty means every document of the project
 */
public record QuestionSample(UUID projectId, long seed, int n, int maxQuestionNo, boolean distinctChunks,
                             List<ChunkKind> kinds, List<UUID> documentIds, int returned,
                             List<StoredQuestion> questions) {

    public QuestionSample {
        kinds = List.copyOf(kinds);
        documentIds = List.copyOf(documentIds);
        questions = List.copyOf(questions);
    }
}
