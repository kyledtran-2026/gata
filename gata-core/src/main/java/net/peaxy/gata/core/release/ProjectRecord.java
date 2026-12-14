package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * {@code data/project.json}: the released project.
 *
 * @param queryInstruction  the instruction GATA-IN embeds this project's queries with (its own, or
 *                          the default when it has none), so GATA-CHAT need not know the default
 * @param questionsPerChunk the most questions a chunk carries in this release; 0 when none
 */
public record ProjectRecord(UUID id, String name, String objectName, @Nullable String description,
                            String queryInstruction, int questionsPerChunk) {

    /** gata_chunk_questions.question_no is at most 20. */
    public static final int MAX_QUESTIONS_PER_CHUNK = 20;

    public ProjectRecord {
        Require.nonNull(id, "id");
        Require.text(name, "name");
        Require.objectName(objectName, "objectName");
        Require.text(queryInstruction, "queryInstruction");
        if (questionsPerChunk < 0 || questionsPerChunk > MAX_QUESTIONS_PER_CHUNK) {
            throw new IllegalArgumentException("questionsPerChunk must be 0 to " + MAX_QUESTIONS_PER_CHUNK
                    + ", not " + questionsPerChunk);
        }
    }
}
