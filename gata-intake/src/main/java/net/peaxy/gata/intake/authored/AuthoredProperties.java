package net.peaxy.gata.intake.authored;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * Limits of step 210 ({@code gata.authored.*}), which reads Markdown, text, CSV, and spreadsheet
 * files without MinerU.
 *
 * @param maxBytes largest file step 210 reads. The file is read into memory whole, because the
 *                 parsers need all of it; a larger one fails its run with a message naming this
 *                 setting. Uploads may be larger (gata.upload.max-file-size), because PDFs go to
 *                 MinerU instead.
 * @param maxCells most cells step 210 takes from one CSV or workbook. Every row becomes row chunks
 *                 that step 700 embeds; past this a spreadsheet is a database, better queried through
 *                 gata_table_rows than searched by vectors.
 */
@Validated
@ConfigurationProperties("gata.authored")
public record AuthoredProperties(
        @NotNull @DefaultValue("50MB") DataSize maxBytes,
        @Positive @DefaultValue("1000000") long maxCells) {
}
