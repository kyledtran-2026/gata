package net.peaxy.gata.intake.llm;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Map;
import java.util.SequencedMap;
import java.util.TreeMap;

/**
 * A short fingerprint of what a model is asked: the prompt texts and the response schema. Every
 * describer derives its {@code PROMPT_VERSION} from its own constants, so the version changes
 * exactly when a prompt or schema changes and nobody has to remember to bump a number.
 *
 * <p>An unordered map ({@code Map.of}, {@code HashMap}) is rendered with its keys sorted before
 * hashing, because {@code Map.of} iterates in an order that differs between JVM runs; hashing its
 * {@code toString()} would give a new version on every start. An ordered map
 * ({@link JsonSchema#ordered}, any {@link SequencedMap}) keeps its order, because that order is sent
 * to the model server and decides the order the model generates the fields in, so reordering them
 * is a change to what the model is asked.
 */
public final class PromptVersion {

    /** Hex characters kept: 12 (48 bits) tells prompt versions apart and stays readable in a table. */
    static final int LENGTH = 12;

    private PromptVersion() {
    }

    /** Fingerprint of the given parts, in order: strings, and maps and lists as JSON schemas are built. */
    public static String of(Object... parts) {
        StringBuilder text = new StringBuilder();
        for (Object part : parts) {
            canonical(part, text);
            text.append('\u0000'); // separator, so ("ab", "c") and ("a", "bc") differ
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, LENGTH);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java runtime", e);
        }
    }

    private static void canonical(Object value, StringBuilder out) {
        switch (value) {
            case null -> out.append("null");
            case SequencedMap<?, ?> map -> entries(map, out);
            case Map<?, ?> map -> {
                Map<String, Object> sorted = new TreeMap<>();
                map.forEach((k, v) -> sorted.put(String.valueOf(k), v));
                entries(sorted, out);
            }
            case Collection<?> list -> {
                out.append('[');
                list.forEach(v -> {
                    canonical(v, out);
                    out.append(',');
                });
                out.append(']');
            }
            default -> out.append(value);
        }
    }

    private static void entries(Map<?, ?> map, StringBuilder out) {
        out.append('{');
        map.forEach((k, v) -> {
            out.append(k).append(':');
            canonical(v, out);
            out.append(',');
        });
        out.append('}');
    }
}
