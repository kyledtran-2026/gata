package net.peaxy.gata.intake.questions;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Hypothetical question settings ({@code gata.questions.*}).
 *
 * @param defaultProfile     built-in question profile used by a project that selects none. Checked at
 *                           startup against the built-ins, so a typo stops the application instead of
 *                           failing every step 60 later.
 * @param maxTokens          output limit of one call, the model's reasoning included. The answer itself
 *                           is at most 20 questions of 300 characters, about 1,500 tokens; the rest is
 *                           room for reasoning. A call that reaches it is a loop or an overlong reasoning
 *                           pass, retried once with another seed.
 * @param maxConcurrentCalls chat calls this instance makes at once for questions, across all runs and
 *                           previews. Set it to what the chat server handles in parallel.
 */
@Validated
@ConfigurationProperties("gata.questions")
public record QuestionProperties(
        @NotBlank @DefaultValue("technician") String defaultProfile,
        @Positive @DefaultValue("4096") int maxTokens,
        @Positive @DefaultValue("1") int maxConcurrentCalls) {
}
