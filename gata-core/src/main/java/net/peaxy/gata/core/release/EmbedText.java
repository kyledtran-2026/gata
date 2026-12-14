package net.peaxy.gata.core.release;

import net.peaxy.gata.core.util.Hashes;

/**
 * The text a chunk is embedded as: its header, a blank line, and its text, or the text alone when
 * the header is empty. The same rule as {@code gata_chunk_embed_text(header, text)} in Postgres,
 * which checks every stored {@code embed_sha256} against it; intake's {@code ChunkText} delegates
 * here, so the database, the pipeline, and every GATA-CHAT reader share one definition.
 */
public final class EmbedText {

    public static final String SEPARATOR = "\n\n";

    private EmbedText() {
    }

    public static String of(String header, String text) {
        return header.isEmpty() ? text : header + SEPARATOR + text;
    }

    /** Lowercase hex SHA-256 of the UTF-8 embedded text: a chunk's {@code embedSha256}. */
    public static String sha256(String header, String text) {
        return Hashes.sha256Hex(of(header, text));
    }
}
