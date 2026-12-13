package net.peaxy.gata.intake.llm;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.SequencedMap;

/**
 * A JSON Schema the model's output must follow (OpenAI "structured outputs"). vLLM and llama.cpp
 * server enforce it while generating, so the output is valid JSON of that shape.
 *
 * <p><b>Property order.</b> The servers turn the schema into a grammar that generates an object's
 * properties in the order the schema lists them. That order decides what the model has already
 * written when it fills a field, so a field the model should decide from its own description (a
 * category, a flag) belongs after that description. {@code Map.of} has no order, and its iteration
 * order changes between JVM runs, so a schema whose property order matters builds its
 * {@code properties} and {@code required} with {@link #ordered}.
 *
 * @param name   short identifier, for example "hypothetical_questions"
 * @param schema the JSON Schema as nested maps and lists
 */
public record JsonSchema(String name, Map<String, Object> schema) {

    public JsonSchema {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(schema, "schema");
    }

    /**
     * An unmodifiable map that keeps the order of its keys, for schema parts whose order is sent to
     * the server: {@code ordered("title", titleSchema, "kind", kindSchema)}.
     *
     * @param keysAndValues key, value, key, value, ...; keys are strings, values are not null
     */
    public static SequencedMap<String, Object> ordered(Object... keysAndValues) {
        if (keysAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("Keys and values must come in pairs");
        }
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            if (!(keysAndValues[i] instanceof String key)) {
                throw new IllegalArgumentException("Key at position " + i + " is not a string: " + keysAndValues[i]);
            }
            Object value = Objects.requireNonNull(keysAndValues[i + 1], () -> "Value of " + key);
            if (map.putIfAbsent(key, value) != null) {
                throw new IllegalArgumentException("Duplicate key: " + key);
            }
        }
        return Collections.unmodifiableSequencedMap(map);
    }

    Map<String, Object> toResponseFormat() {
        return Map.of("type", "json_schema",
                "json_schema", Map.of("name", name, "schema", schema, "strict", true));
    }
}
