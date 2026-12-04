package local.kdt.gata.llm;

import java.util.Map;
import java.util.Objects;

/**
 * A JSON Schema the model's output must follow (OpenAI "structured outputs"). vLLM and llama.cpp
 * server enforce it while generating, so the output is valid JSON of that shape.
 *
 * @param name   short identifier, for example "hypothetical_questions"
 * @param schema the JSON Schema as nested maps and lists
 */
public record JsonSchema(String name, Map<String, Object> schema) {

    public JsonSchema {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(schema, "schema");
    }

    Map<String, Object> toResponseFormat() {
        return Map.of("type", "json_schema",
                "json_schema", Map.of("name", name, "schema", schema, "strict", true));
    }
}
