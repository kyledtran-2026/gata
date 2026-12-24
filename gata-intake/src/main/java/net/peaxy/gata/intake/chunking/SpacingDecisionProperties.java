package net.peaxy.gata.intake.chunking;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the chat model's readings of letter-spaced clauses ({@code gata.spacing-decisions.*}).
 *
 * @param batchSize    clauses per chat call. Each answer repeats its clause, so a batch costs about
 *                     twice its clauses in tokens; 10 keeps a call well under the output limit.
 * @param maxTokens    output limit of one call, reasoning included; a call that reaches it is retried
 *                     once with another seed, then its clauses stay open
 * @param maxClauses   clauses one request decides at most; call again for the rest
 * @param scanLimit    stored clauses read to find the open ones, most frequent first
 */
@Validated
@ConfigurationProperties("gata.spacing-decisions")
public record SpacingDecisionProperties(
        @Positive @DefaultValue("10") int batchSize,
        @Positive @DefaultValue("8192") int maxTokens,
        @Positive @DefaultValue("500") int maxClauses,
        @Positive @DefaultValue("20000") int scanLimit) {
}
