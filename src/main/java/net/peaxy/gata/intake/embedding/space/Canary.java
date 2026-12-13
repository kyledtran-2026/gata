package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.intake.embedding.EmbeddingSpec;
import net.peaxy.gata.intake.embedding.QuerySpec;

/**
 * One canary: a fixed text with the vector the space's model gave it at registration.
 *
 * @param canaryNo  position in the set, from 1
 * @param text      the text before any template
 * @param reference vector from registration, normalized as stored vectors are
 */
public record Canary(int canaryNo, Role role, String text, float[] reference) {

    public enum Role { DOCUMENT, QUERY }

    /** The model input: through the document template, or the query template with the space's canary instruction. */
    public String input(EmbeddingSpace space) {
        return switch (role) {
            case DOCUMENT -> space.spec().documentInput(text);
            case QUERY -> space.canaryQuerySpec().apply(text);
        };
    }

    /** Model input for a space that is not stored yet. */
    static String input(Role role, String text, EmbeddingSpec spec, QuerySpec canaryQuery) {
        return switch (role) {
            case DOCUMENT -> spec.documentInput(text);
            case QUERY -> canaryQuery.apply(text);
        };
    }
}
