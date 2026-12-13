package net.peaxy.gata.intake.extraction.table;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Table settings ({@code gata.extraction.table.*}).
 *
 * @param maxPromptRows      rows of a table shown to the description model. The first rows show
 *                           what the table is; the total row count is given so the model does not
 *                           describe a 300-row parts list as a short one.
 * @param maxCellChars       longest cell text in the prompt; longer cells are cut at a space
 * @param maxConcurrentCalls chat calls this instance makes at once for table descriptions, across
 *                           all runs. Set it to what the chat server handles in parallel.
 * @param chunkMaxChars      longest row chunk the serializer writes, header lines included. A
 *                           single row longer than this is a chunk of its own.
 * @param maxTokens          output limit of a description call, set above the longest answer the
 *                           schema allows (see {@link TableDescription}): codes and part numbers
 *                           take one token per two or three characters, so the longest answer
 *                           reaches about 5,000 tokens. A loop is ended earlier by the schema's
 *                           length limits and the retry with another seed.
 */
@Validated
@ConfigurationProperties("gata.extraction.table")
public record TableDescriptionProperties(
        @Positive @DefaultValue("25") int maxPromptRows,
        @Positive @DefaultValue("200") int maxCellChars,
        @Positive @DefaultValue("1") int maxConcurrentCalls,
        @Positive @DefaultValue("1500") int chunkMaxChars,
        @Positive @DefaultValue("6144") int maxTokens) {
}
