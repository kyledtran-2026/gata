package net.peaxy.gata.core.release.feedback;

/** The retrieval lists that found a result before fusion, as GATA-IN's search names them. */
public enum RetrievalList {
    /** Nearest CONTENT vectors. */
    CONTENT,
    /** Nearest QUESTION vectors: a generated question of the chunk matched. */
    QUESTION,
    /** Full text and code search. */
    KEYWORD
}
