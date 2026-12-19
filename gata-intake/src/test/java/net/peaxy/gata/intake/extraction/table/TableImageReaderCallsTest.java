package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.llm.LlmCall;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Which calls step 310's reader keeps with a page it could not read: every call that failed, the
 * first try and its retry, whether the server rejected the answer or the grid failed the checks.
 */
class TableImageReaderCallsTest {

    private static final TableImageReader.Context CONTEXT =
            new TableImageReader.Context("Manual", "7 Parts", "Table 7-8", "7-215", List.of());

    private final LlmService llm = mock(LlmService.class);
    private final TableImageReader reader = new TableImageReader(llm, new TableReextractionProperties(8192));

    /**
     * withPermit on a mock returns null without running the work, so it runs the supplier here as the
     * real one does once it holds the permit. doAnswer, because the method is generic in its result.
     */
    @BeforeEach
    void permitRunsTheWork() {
        doAnswer(inv -> inv.<Supplier<?>>getArgument(1).get()).when(llm).withPermit(any(), any());
        when(llm.visionModel()).thenReturn("vision");
    }

    @Test
    void rejectedAnswerAndUnusableGridAreBothKept() {
        LlmCall first = call("first");
        LlmCall second = call("second");
        // doReturn: the method is generic in its answer type, which any() leaves to Object.
        doThrow(new LlmException.Rejected("HTTP 400").attach(first))
                .doReturn(new LlmService.Completion<>(new TableImageReader.Answer(List.of()), 900, 12, 0, second))
                .when(llm).describeImageJsonCompletion(anyString(), anyString(), any(), anyString(), any(), any(), any());

        TableImageReader.Outcome outcome = reader.read(new byte[]{1, 2, 3}, "image/jpeg", CONTEXT);

        TableImageReader.Outcome.Failed failed = assertInstanceOf(TableImageReader.Outcome.Failed.class, outcome);
        assertThat(failed.error()).isEqualTo("No rows read (also after a retry with another seed)");
        assertThat(failed.calls()).extracting(FailedCall::kind)
                .containsExactly(FailedCall.Kind.REJECTED, FailedCall.Kind.NO_USABLE_ANSWER);
        assertThat(failed.calls()).extracting(FailedCall::call).containsExactly(first, second);
    }

    @Test
    void aReadPageKeepsNoCalls() {
        doReturn(new LlmService.Completion<>(new TableImageReader.Answer(List.of(
                List.of("Item", "Part number"), List.of("1", "7552214"))), 900, 40, 0, call("ok")))
                .when(llm).describeImageJsonCompletion(anyString(), anyString(), any(), anyString(), any(), any(), any());

        assertInstanceOf(TableImageReader.Outcome.Read.class,
                reader.read(new byte[]{1, 2, 3}, "image/jpeg", CONTEXT));
    }

    private static LlmCall call(String id) {
        return new LlmCall(URI.create("http://vision:8000/v1"), "/chat/completions",
                JsonMapper.builder().build().createObjectNode().put("id", id), List.of(), null, Duration.ofSeconds(1));
    }
}