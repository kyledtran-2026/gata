package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * A question step 600 stored, with enough of its chunk to cite it and to score a search against it.
 * The project sample and the document export return this one type, so a test fixture can be built
 * from either.
 *
 * @param fileName    the document's original file name, as evaluation sets name documents
 * @param ordinal     the chunk's position in its run, from 1
 * @param sectionPath the chunk's breadcrumb; null before the first heading (stored as an empty string)
 * @param pageLabels  printed page labels; empty for authored text and uploaded images
 * @param questionNo  position in the model's answer, from 1; 1 is the most likely question
 * @param model       the model that wrote the question's set
 */
public record StoredQuestion(UUID chunkId, UUID documentId, String fileName, int ordinal, ChunkKind kind,
                             @Nullable String sectionPath, List<String> pageLabels, int questionNo, String question,
                             String model, String promptVersion) {

    public StoredQuestion {
        pageLabels = List.copyOf(pageLabels);
        sectionPath = sectionPath == null || sectionPath.isEmpty() ? null : sectionPath;
    }

    /** Where this question sits in its run's export order. */
    public QuestionPosition position() {
        return new QuestionPosition(ordinal, questionNo);
    }
}
