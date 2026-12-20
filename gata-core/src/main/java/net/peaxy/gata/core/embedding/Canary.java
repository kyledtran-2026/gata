package net.peaxy.gata.core.embedding;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * One canary: a fixed text with the vector the space's model gave it at registration.
 *
 * @param canaryNo  position in the set, from 1
 * @param text      the text before any template
 * @param reference vector from registration, normalized as stored vectors are
 */
public record Canary(int canaryNo, Role role, String text, float[] reference) {

    @Catalogued(name = "canaryRole", description = "Which template a canary text is embedded through.",
            columns = "gata_embedding_canaries.role")
    public enum Role implements CodedValue {

        DOCUMENT("Document",
                "Embedded through the space's document template, as stored chunks are."),
        QUERY("Query",
                "Embedded through the space's query template with its canary instruction.");

        private final String label;
        private final String description;

        Role(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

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
