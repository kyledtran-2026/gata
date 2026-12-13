package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.common.util.Hashes;

/**
 * The text a chunk is embedded as. Mirrors {@code gata_chunk_embed_text(header, text)} in V1_16:
 * header, a blank line, and the text, or the text alone when there is no header. The database
 * checks {@code embed_sha256} against its own function, so the two cannot drift apart unnoticed.
 */
public final class ChunkText {

    static final String SEPARATOR = "\n\n";

    private ChunkText() {
    }

    public static String embedText(String header, String text) {
        return header.isEmpty() ? text : header + SEPARATOR + text;
    }

    public static String embedSha256(String header, String text) {
        return Hashes.sha256Hex(embedText(header, text));
    }
}
