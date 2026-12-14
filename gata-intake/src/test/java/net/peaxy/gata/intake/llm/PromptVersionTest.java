package net.peaxy.gata.intake.llm;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class PromptVersionTest {

    @Test
    void unorderedMapOrderDoesNotChangeTheVersion() {
        Map<String, Object> ab = new HashMap<>();
        ab.put("a", "string");
        ab.put("b", List.of("x", "y"));
        Map<String, Object> ba = new HashMap<>();
        ba.put("b", List.of("x", "y"));
        ba.put("a", "string");

        assertEquals(PromptVersion.of("system", "user", ab), PromptVersion.of("system", "user", ba));
        assertEquals(PromptVersion.of("system", "user", ab),
                PromptVersion.of("system", "user", Map.of("b", List.of("x", "y"), "a", "string")));
        assertEquals(12, PromptVersion.of("system").length());
    }

    @Test
    void orderedMapOrderChangesTheVersion() {
        Map<String, Object> ab = new LinkedHashMap<>();
        ab.put("a", "string");
        ab.put("b", "boolean");
        Map<String, Object> ba = new LinkedHashMap<>();
        ba.put("b", "boolean");
        ba.put("a", "string");

        assertNotEquals(PromptVersion.of(ab), PromptVersion.of(ba),
                "the order of an ordered map is the order the model generates the fields in");
        assertEquals(PromptVersion.of(ab), PromptVersion.of(JsonSchema.ordered("a", "string", "b", "boolean")));
    }

    @Test
    void anyChangeChangesTheVersion() {
        String base = PromptVersion.of("system", "user", Map.of("kind", Map.of("enum", List.of("A", "B"))));

        assertNotEquals(base, PromptVersion.of("system.", "user", Map.of("kind", Map.of("enum", List.of("A", "B")))));
        assertNotEquals(base, PromptVersion.of("system", "user", Map.of("kind", Map.of("enum", List.of("A", "C")))));
        assertNotEquals(PromptVersion.of("ab", "c"), PromptVersion.of("a", "bc"), "parts are kept apart");
    }
}
