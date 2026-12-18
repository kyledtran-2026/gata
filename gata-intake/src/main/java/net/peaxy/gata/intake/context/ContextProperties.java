package net.peaxy.gata.intake.context;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import net.peaxy.gata.intake.chunking.ChunkKind;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.util.List;
import java.util.Set;

/**
 * Context lines of step 500 ({@code gata.context.*}).
 *
 * @param enabled            whether step 500 writes context lines. Off by default: it is one chat
 *                           call per chunk, and it is turned on when the evaluation shows misses it
 *                           would fix. Turned off, step 500 removes the lines a run has.
 * @param kinds              chunk kinds that get a line. TEXT by default: table and figure chunks
 *                           already carry a model-written description.
 * @param minTokens          chunks with fewer tokens of text get none; a short chunk is mostly its heading
 * @param maxTokens          output limit of one call, reasoning included
 * @param maxConcurrentCalls chat calls at once for context lines, across all runs
 * @param openingChars       length of the section's opening shown with a chunk that does not open it
 */
@Validated
@ConfigurationProperties("gata.context")
public record ContextProperties(
        @DefaultValue("false") boolean enabled,
        @NotNull @DefaultValue("TEXT") List<ChunkKind> kinds,
        @PositiveOrZero @DefaultValue("40") int minTokens,
        @Positive @DefaultValue("2048") int maxTokens,
        @Positive @DefaultValue("1") int maxConcurrentCalls,
        @Positive @DefaultValue("600") int openingChars) {

    public ContextProperties {
        kinds = List.copyOf(kinds);
    }

    public boolean selects(ChunkKind kind) {
        return Set.copyOf(kinds).contains(kind);
    }
}
