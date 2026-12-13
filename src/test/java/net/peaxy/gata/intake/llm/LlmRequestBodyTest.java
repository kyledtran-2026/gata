package net.peaxy.gata.intake.llm;

import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class LlmRequestBodyTest {

    private static LlmProperties.ModelSettings settings(double temperature, Integer topK, Double minP,
                                                        Map<String, Object> extra) {
        return new LlmProperties.ModelSettings(URI.create("http://localhost:8789/v1"), "gemma4-12b", null, temperature,
                0.95, topK, minP, 8192, null, extra, 2, Duration.ofSeconds(5), Duration.ofSeconds(10),
                Duration.ofMinutes(10), DataSize.ofMegabytes(20));
    }

    @Test
    void unsetSamplingFieldsAreLeftOut() {
        Map<String, Object> body = LlmService.requestBody(settings(0.4, null, null, null), List.of(), null,
                LlmCallOptions.DEFAULT);

        assertEquals(0.4, body.get("temperature"));
        assertEquals(8192, body.get("max_tokens"));
        assertFalse(body.containsKey("top_k"));
        assertFalse(body.containsKey("min_p"));
        assertFalse(body.containsKey("seed"));
        assertFalse(body.containsKey("response_format"));
    }

    @Test
    void callOptionsOverrideTheModelSettings() {
        LlmCallOptions retry = LlmCallOptions.maxTokens(3072).retry(42, 0.7);

        Map<String, Object> body = LlmService.requestBody(settings(0.4, 64, 0.05, null), List.of(), Map.of("type", "json_schema"),
                retry);

        assertEquals(3072, body.get("max_tokens"));
        assertEquals(42, body.get("seed"));
        assertEquals(0.7, body.get("temperature"), "the floor raises a lower temperature");
        assertEquals(64, body.get("top_k"));
        assertEquals(0.05, body.get("min_p"));
        assertEquals(0.9, LlmService.requestBody(settings(0.9, null, null, null), List.of(), null, retry).get("temperature"),
                "a higher temperature is kept");
    }

    @Test
    void extraParamsAreTypedAndNeverOverrideGataFields() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("dry_multiplier", "0.8");
        extra.put("dry_allowed_length", "2");
        extra.put("cache_prompt", "true");
        extra.put("max_tokens", "99999");

        Map<String, Object> body = LlmService.requestBody(settings(0.4, null, null, extra), List.of(), null,
                LlmCallOptions.maxTokens(3072));

        assertEquals(0.8, body.get("dry_multiplier"));
        assertEquals(2L, body.get("dry_allowed_length"));
        assertEquals(true, body.get("cache_prompt"));
        assertEquals(3072, body.get("max_tokens"));
    }
}
