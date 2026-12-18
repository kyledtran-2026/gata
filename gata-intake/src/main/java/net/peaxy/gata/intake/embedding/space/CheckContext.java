package net.peaxy.gata.intake.embedding.space;

/** Why a canary check ran; stored in gata_embedding_checks.context. */
public enum CheckContext {
    /** Right after a space's canaries were stored: proves the server reproduces its own vectors. */
    REGISTER,
    STARTUP,
    /** Start of an attempt of the embedding step (700). */
    EMBED_STEP,
    BACKFILL,
    /** POST /api/v1/embedding-spaces/{id}/check. */
    MANUAL
}
