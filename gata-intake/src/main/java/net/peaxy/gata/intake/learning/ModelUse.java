package net.peaxy.gata.intake.learning;

import org.jspecify.annotations.Nullable;

/**
 * The model a proposal was written with and what it cost: gata_learning_proposals.model,
 * prompt_version, prompt_tokens and output_tokens. Recorded so proposals made by different models or
 * prompts are told apart, and the cost of a method can be compared with what it gained.
 *
 * @param promptVersion fingerprint of everything the model was asked (ProfileGenerationPrompt.version())
 * @param promptTokens  tokens sent over every call, when the server reported usage
 * @param outputTokens  tokens generated over every call, reasoning included, when reported
 */
public record ModelUse(String model, String promptVersion, @Nullable Integer promptTokens,
                       @Nullable Integer outputTokens) {
}
