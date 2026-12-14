package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.release.EmbedText;

/**
 * The text a chunk is embedded as. Mirrors {@code gata_chunk_embed_text(header, text)} in V1_16:
 * header, a blank line, and the text, or the text alone when there is no header. The database
 * checks {@code embed_sha256} against its own function, so the two cannot drift apart unnoticed.
 *
 * <p>The rule itself is core's {@link EmbedText}, because GATA-CHAT checks every released chunk's
 * {@code embedSha256} with it and builds its keyword index from the same text.
 */
public final class ChunkText {

    static final String SEPARATOR = EmbedText.SEPARATOR;

    private ChunkText() {
    }

    public static String embedText(String header, String text) {
        return EmbedText.of(header, text);
    }

    public static String embedSha256(String header, String text) {
        return EmbedText.sha256(header, text);
    }
}
