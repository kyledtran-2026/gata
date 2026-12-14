package net.peaxy.gata.core.embedding;

import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;

/**
 * One canary: a fixed text with the vector the space's model gave it at registration.
 *
 * @param canaryNo  position in the set, from 1
 * @param text      the text before any template
 * @param reference vector from registration, normalized as stored vectors are
 */
public record Canary(int canaryNo, Role role, String text, float[] reference) {

    public enum Role { DOCUMENT, QUERY }

    /** The model input: through the document template, or the query template with the canary instruction. */
    public String input(EmbeddingSpec spec, QuerySpec canaryQuery) {
        return input(role, text, spec, canaryQuery);
    }

    /** Model input for a canary that has no reference vector yet, as at registration. */
    public static String input(Role role, String text, EmbeddingSpec spec, QuerySpec canaryQuery) {
        return switch (role) {
            case DOCUMENT -> spec.documentInput(text);
            case QUERY -> canaryQuery.apply(text);
        };
    }
}
