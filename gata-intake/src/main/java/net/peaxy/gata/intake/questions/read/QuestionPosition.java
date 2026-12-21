package net.peaxy.gata.intake.questions.read;

/**
 * A place in a run's questions, ordered by chunk ordinal and then question number: the key the
 * document export pages on. Paging after a position rather than skipping an offset means a page
 * starts right after the last question returned, even if a refresh rewrote sets earlier in the
 * document meanwhile.
 *
 * @param ordinal    chunk ordinal; 0 only in {@link #START}
 * @param questionNo question number; 0 only in {@link #START}
 */
public record QuestionPosition(int ordinal, int questionNo) {

    /** Before the first question of any run: ordinals and question numbers start at 1. */
    public static final QuestionPosition START = new QuestionPosition(0, 0);

    public QuestionPosition {
        if (ordinal < 0 || questionNo < 0) {
            throw new IllegalArgumentException("ordinal and questionNo must not be negative");
        }
    }
}
