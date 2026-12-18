package net.peaxy.gata.intake.questions;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Hypothetical question settings ({@code gata.questions.*}).
 *
 * @param defaultProfile         built-in question profile used by a project that selects none. Checked at
 *                               startup against the built-ins, so a typo stops the application instead of
 *                               failing every step 600 later.
 * @param maxTokens              output limit of one call, the model's reasoning included. The answer itself
 *                               is at most 20 questions of 300 characters, about 1,500 tokens; the rest is
 *                               room for reasoning. A call that reaches it is a loop or an overlong reasoning
 *                               pass, retried once with another seed.
 * @param maxConcurrentCalls     chat calls this instance makes at once for questions, across all runs and
 *                               previews. Set it to what the chat server handles in parallel.
 * @param maxConsecutiveTimeouts chunks in a row whose call may time out before step 600 stops and retries.
 *                               A single timeout is the chunk's: it gets a FAILED set and the step goes
 *                               on. This many in a row are the server's or a gateway's, and going on would
 *                               only make every remaining chunk wait out the same timeout.
 */
@Validated
@ConfigurationProperties("gata.questions")
public record QuestionProperties(
        @NotBlank @DefaultValue("technician") String defaultProfile,
        @Positive @DefaultValue("4096") int maxTokens,
        @Positive @DefaultValue("1") int maxConcurrentCalls,
        @Positive @DefaultValue("3") int maxConsecutiveTimeouts) {
}
