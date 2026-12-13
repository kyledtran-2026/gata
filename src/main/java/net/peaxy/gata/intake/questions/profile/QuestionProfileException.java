package net.peaxy.gata.intake.questions.profile;

import java.util.List;

/** Problems with question profiles. Sealed, so the handler maps every case to a status. */
public sealed abstract class QuestionProfileException extends RuntimeException
        permits QuestionProfileException.Invalid, QuestionProfileException.NotFound,
        QuestionProfileException.BadSelection {

    private QuestionProfileException(String message) {
        super(message);
    }

    /** The profile text breaks the format; {@code problems} lists every error found, not just the first. */
    public static final class Invalid extends QuestionProfileException {
        private final List<String> problems;

        public Invalid(List<String> problems) {
            super("Invalid question profile: " + String.join("; ", problems));
            this.problems = List.copyOf(problems);
        }

        public List<String> problems() {
            return problems;
        }
    }

    /** No such profile, or not one the customer may use. */
    public static final class NotFound extends QuestionProfileException {
        public NotFound(String message) {
            super(message);
        }
    }

    /** A selection request that names no profile, or both an id and a name. */
    public static final class BadSelection extends QuestionProfileException {
        public BadSelection(String message) {
            super(message);
        }
    }
}
