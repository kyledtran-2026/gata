package net.peaxy.gata.chat.core.store;

import java.util.UUID;

/**
 * A chunk found through one of its questions.
 *
 * @param distance   cosine distance of the chunk's closest question to the query; lower is closer
 * @param questionNo that question's number, 1 being the most likely question
 * @param question   its text, which explains to a reader why the chunk was found
 */
public record QuestionHit(UUID chunkId, double distance, int questionNo, String question) {
}
