package net.peaxy.gata.intake.questions.read;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * One page of a run's questions, in chunk order and then question order.
 *
 * @param projectId the document's project, for the {@code projects} of an evaluation set
 * @param runId     the run the page comes from; every page of one export has the same
 * @param activeRun whether that run is the document's active run now
 * @param next      the {@code after} of the next page; null on the last page
 */
public record QuestionPage(UUID documentId, UUID projectId, UUID runId, boolean activeRun,
                           List<StoredQuestion> questions, @Nullable String next) {

    public QuestionPage {
        questions = List.copyOf(questions);
    }
}
