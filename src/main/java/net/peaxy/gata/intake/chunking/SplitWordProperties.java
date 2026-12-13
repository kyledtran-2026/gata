package net.peaxy.gata.intake.chunking;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the chat model's split-word decisions ({@code gata.split-words.*}).
 *
 * @param batchSize    forms per chat call. The answer is a few tokens per form, so a batch costs
 *                     little more than one form, and a model judges a form no worse among 20 others.
 * @param maxTokens    output limit of one call, reasoning included; a call that reaches it is retried
 *                     once with another seed, then its forms stay undecided
 * @param contexts     sentences shown per form, from the project's active chunks
 * @param contextChars length of each sentence shown, centred on the form
 * @param maxForms     forms one request decides at most; call again for the rest
 */
@Validated
@ConfigurationProperties("gata.split-words")
public record SplitWordProperties(
        @Positive @DefaultValue("20") int batchSize,
        @Positive @DefaultValue("4096") int maxTokens,
        @Positive @DefaultValue("3") int contexts,
        @Positive @DefaultValue("200") int contextChars,
        @Positive @DefaultValue("500") int maxForms) {
}
