package net.peaxy.gata.intake.questions.read;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * Where the next page of a document's questions starts: the run being exported and the last
 * question returned. Handed out as {@code next} and taken back as {@code after}.
 *
 * <p>The run is part of the cursor so one export stays on one run: if another run of the document
 * completes while a client pages, the remaining pages still come from the run the export began on.
 *
 * <p>Opaque to clients (base64url of {@code v1:<run>:<ordinal>:<questionNo>}) so its form can change;
 * the version prefix lets a later form refuse this one with a clear 400 instead of misreading it.
 * It is not signed: a made-up cursor can only name a run of the document in the path, which the
 * service checks, and so reads nothing the caller could not read with {@code runId}.
 */
public record QuestionCursor(UUID runId, QuestionPosition after) {

    private static final String VERSION = "v1";
    /** Far above the 60 characters a real cursor takes; anything longer is refused before decoding. */
    private static final int MAX_LENGTH = 200;

    public QuestionCursor {
        if (after.ordinal() < 1 || after.questionNo() < 1) {
            throw new IllegalArgumentException("A cursor points at a question, so ordinal and questionNo start at 1");
        }
    }

    public String encode() {
        String plain = VERSION + ":" + runId + ":" + after.ordinal() + ":" + after.questionNo();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * The cursor a value of {@code next} stands for.
     *
     * @throws QuestionReadException.Invalid for anything {@link #encode()} did not write
     */
    public static QuestionCursor decode(String text) {
        if (text.length() > MAX_LENGTH) {
            throw invalid();
        }
        try {
            String plain = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.US_ASCII);
            String[] parts = plain.split(":", -1);
            if (parts.length != 4 || !parts[0].equals(VERSION)) {
                throw invalid();
            }
            UUID runId = UUID.fromString(parts[1]);
            // UUID.fromString also takes short forms such as 1-2-3-4-5; only what encode writes is a cursor.
            if (!runId.toString().equals(parts[1])) {
                throw invalid();
            }
            return new QuestionCursor(runId,
                    new QuestionPosition(Integer.parseInt(parts[2]), Integer.parseInt(parts[3])));
        } catch (IllegalArgumentException e) {
            // Bad base64, a malformed id, a number that does not parse, or a position before the first question.
            throw invalid();
        }
    }

    private static QuestionReadException.Invalid invalid() {
        return new QuestionReadException.Invalid("after is not a cursor this API returned; pass a 'next' value unchanged");
    }
}
