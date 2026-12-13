package net.peaxy.gata.intake.embedding.token;

/**
 * Counts the tokens an embedding model reads for a text. The chunker sizes chunks with it and
 * checks every chunk against the model's budget before storing it.
 *
 * <p>Counts are of the text alone, without the special tokens the model adds to every input (an
 * end-of-text token for Qwen3, {@code [CLS]}/{@code [SEP]} for BERT models). Those are a fixed
 * cost per input, subtracted once from the budget as {@code special-tokens}, so a chunk's count
 * does not depend on where it ends up in a request.
 *
 * <p>Implementations are safe to call from many threads at once.
 */
public interface TokenCounter {

    int count(String text);
}
