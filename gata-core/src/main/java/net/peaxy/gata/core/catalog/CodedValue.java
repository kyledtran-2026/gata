package net.peaxy.gata.core.catalog;

import java.util.Map;

/**
 * A value GATA stores or returns from a fixed set (a status, a kind, a reason, a pipeline step),
 * with what a person reads for it. Every such set is a Java enum implementing this interface, so
 * the value, its text, and its attributes are declared in one place and the enum catalog can serve
 * them to the UI.
 *
 * <p>{@link #code()} is the value as stored and sent, and never changes once data holds it: for
 * most enums the constant name ({@code PENDING}), for a few the database's own spelling
 * ({@code parse_mineru}, {@code halfvec}). {@link #label()} and {@link #description()} are text
 * for people and may be reworded at any time.
 */
public interface CodedValue {

    /** The value as stored in the database and sent in the API. */
    String code();

    /** Short text for a UI: a column value, a filter option, a badge. */
    String label();

    /** One sentence on what the value means. */
    String description();

    /**
     * Further facts about the value that a UI may show or sort by, such as a step's id and phase.
     * Values are strings, numbers, booleans, or null. Empty for most enums.
     */
    default Map<String, Object> attributes() {
        return Map.of();
    }
}
