package net.peaxy.gata.intake.questions;

import java.util.List;

/**
 * The JSON shape the model returns ({@link QuestionPrompt#schema}).
 *
 * @param questions as written, most likely first; {@link QuestionGenerator#clean} tidies them
 */
public record GeneratedQuestions(List<String> questions) {

    public GeneratedQuestions {
        questions = questions == null ? List.of() : questions;
    }
}
