package net.peaxy.gata.intake.llm.failure;

import net.peaxy.gata.core.llm.LlmCall;
import net.peaxy.gata.core.llm.LlmException;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailedCallTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    static LlmCall call(String model) {
        return new LlmCall(URI.create("http://model:8000/v1"), "/chat/completions",
                JSON.createObjectNode().put("model", model), List.of(), null, Duration.ofSeconds(3));
    }

    private static JacksonException parseError() {
        try {
            JSON.readTree("{\"items\": [");
        } catch (JacksonException e) {
            return e;
        }
        throw new AssertionError("expected a parse error");
    }

    @Test
    void theKindComesFromTheExceptionNotItsMessage() {
        assertEquals(FailedCall.Kind.TRUNCATED, FailedCall.kindOf(new LlmException.Truncated("anything")));
        assertEquals(FailedCall.Kind.INVALID_JSON,
                FailedCall.kindOf(new LlmException.Rejected("worded any way", parseError())));
        assertEquals(FailedCall.Kind.REJECTED, FailedCall.kindOf(new LlmException.Rejected("HTTP 400: too long")));
    }

    @Test
    void addKeepsTheExceptionsCall() {
        LlmCall call = call("gemma4-12b");
        List<FailedCall> calls = new ArrayList<>();

        FailedCall.add(calls, (LlmException.Rejected) new LlmException.Truncated("cut off").attach(call));

        assertEquals(1, calls.size());
        assertSame(call, calls.getFirst().call());
        assertEquals("cut off", calls.getFirst().error());
        assertEquals(FailedCall.Kind.TRUNCATED, calls.getFirst().kind());
    }

    @Test
    void anExceptionWithoutACallAddsNothing() {
        List<FailedCall> calls = new ArrayList<>();

        FailedCall.add(calls, FailedCall.Kind.TIMED_OUT, new LlmException.TimedOut("504", null));

        assertTrue(calls.isEmpty());
    }

    @Test
    void aChunkItemNeedsItsChunkIdAndOnlyChunkItemsHaveOne() {
        assertThrows(IllegalArgumentException.class,
                () -> new ItemRef(ItemRef.Type.CHUNK, "x", "chunk 1", null, null, null));
        ItemRef image = ItemRef.image(1234, 216, "element 1234, page 217");
        assertEquals("element:1234", image.key());
    }

    @Test
    void theStoredModelIsTheOneTheRequestNamed() {
        assertEquals("qwen3-14b", LlmFailureRepository.model(call("qwen3-14b")));
    }
}
