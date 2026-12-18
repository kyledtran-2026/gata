package net.peaxy.gata.core.release;

import net.peaxy.gata.core.util.Hashes;

import java.util.UUID;

/**
 * A line of {@code data/questions.ndjson}: a hypothetical question a chunk answers (step 600).
 * Line <i>i</i> has vector <i>i</i> of {@code vectors/questions.f16}.
 *
 * @param questionNo     1 is the most likely question; a release carries 1..questionsPerChunk
 * @param questionSha256 SHA-256 of {@code text}
 */
public record QuestionRecord(UUID chunkId, int questionNo, String text, String questionSha256) {

    public QuestionRecord {
        Require.nonNull(chunkId, "chunkId");
        if (questionNo < 1 || questionNo > ProjectRecord.MAX_QUESTIONS_PER_CHUNK) {
            throw new IllegalArgumentException("questionNo must be 1 to " + ProjectRecord.MAX_QUESTIONS_PER_CHUNK
                    + ", not " + questionNo);
        }
        Require.text(text, "text");
        Require.sha256(questionSha256, "questionSha256");
    }

    public boolean hashMatches() {
        return Hashes.sha256Hex(text).equals(questionSha256);
    }
}
