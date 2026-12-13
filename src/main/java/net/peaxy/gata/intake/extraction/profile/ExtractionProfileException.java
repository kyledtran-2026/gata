package net.peaxy.gata.intake.extraction.profile;

import java.util.List;

/** Problems with extraction profiles. Sealed, so the controller maps every case to a status. */
public sealed abstract class ExtractionProfileException extends RuntimeException
        permits ExtractionProfileException.Invalid, ExtractionProfileException.NotFound {

    private ExtractionProfileException(String message) {
        super(message);
    }

    /** The profile text breaks the format; {@code problems} lists every error found, not just the first. */
    public static final class Invalid extends ExtractionProfileException {
        private final List<String> problems;

        public Invalid(List<String> problems) {
            super("Invalid extraction profile: " + String.join("; ", problems));
            this.problems = List.copyOf(problems);
        }

        public List<String> problems() {
            return problems;
        }
    }

    public static final class NotFound extends ExtractionProfileException {
        public NotFound(String message) {
            super(message);
        }
    }
}
