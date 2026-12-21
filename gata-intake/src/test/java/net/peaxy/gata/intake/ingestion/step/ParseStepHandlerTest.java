package net.peaxy.gata.intake.ingestion.step;

import net.peaxy.gata.intake.ingestion.settings.DocumentParseOptionsRepository;
import net.peaxy.gata.intake.ingestion.worker.RunRepository;
import net.peaxy.gata.intake.mineru.MineruException;
import net.peaxy.gata.intake.mineru.MineruProperties;
import net.peaxy.gata.intake.mineru.MineruProperties.OcrMode;
import net.peaxy.gata.intake.mineru.MineruProperties.ParseOptions;
import net.peaxy.gata.intake.mineru.MineruProperties.Tier;
import net.peaxy.gata.intake.mineru.MineruService;
import net.peaxy.gata.intake.mineru.MineruTask;
import net.peaxy.gata.intake.mineru.ParseOverride;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Step 200's choice of parse options: the configured options with the document's override, recorded
 * on the run before MinerU gets the document. MinerU is a mock that fails the parse once submitted,
 * so the tests stop before anything is stored.
 */
class ParseStepHandlerTest {

    private static final UUID RUN = UUID.fromString("0195f0c2-0000-7000-8000-000000000200");
    private static final UUID DOCUMENT = UUID.fromString("0195f0c2-0000-7000-8000-00000000d0c1");
    private static final URI MINERU = URI.create("http://mineru:8000");
    private static final ParseOptions CONFIGURED = new ParseOptions(Tier.STANDARD, OcrMode.AUTO);

    private MineruService mineru;
    private RunRepository runs;
    private DocumentParseOptionsRepository parseOptions;
    private ParseStepHandler handler;

    @BeforeEach
    void setUp() {
        mineru = mock(MineruService.class);
        runs = mock(RunRepository.class);
        parseOptions = mock(DocumentParseOptionsRepository.class);
        MineruProperties props = new MineruProperties(MineruProperties.Mode.ROUTER, MINERU, List.of(),
                Duration.ofSeconds(10), Duration.ofSeconds(180), Duration.ofSeconds(3), Duration.ofSeconds(5),
                Duration.ofMinutes(45), Duration.ofMinutes(10), CONFIGURED);
        handler = new ParseStepHandler(mineru, props, mock(ObjectStoreService.class), runs, parseOptions);

        when(parseOptions.recordOnRun(eq(RUN), anyString(), any())).thenReturn(true);
        when(mineru.submit(any(), any())).thenReturn(new MineruTask("job_1", MINERU));
        when(runs.setMineruTask(any(), anyString(), anyString(), any())).thenReturn(true);
        when(mineru.awaitCompletion(any(), any(), any()))
                .thenThrow(new MineruException.TaskFailed("stopped by the test"));
    }

    @Test
    void theDocumentsOverrideIsSentAndRecordedFirst() {
        when(parseOptions.override(DOCUMENT)).thenReturn(new ParseOverride(OcrMode.OCR, null));

        StepResult result = handler.execute(context(null));

        ParseOptions expected = new ParseOptions(Tier.STANDARD, OcrMode.OCR);
        InOrder order = inOrder(parseOptions, mineru);
        order.verify(parseOptions).recordOnRun(RUN, "worker-1", expected);
        order.verify(mineru).submit(any(), eq(expected));
        assertThat(result).isInstanceOf(StepResult.Fail.class);
    }

    @Test
    void withoutAnOverrideTheConfiguredOptionsAreSent() {
        when(parseOptions.override(DOCUMENT)).thenReturn(ParseOverride.NONE);

        handler.execute(context(null));

        verify(parseOptions).recordOnRun(RUN, "worker-1", CONFIGURED);
        verify(mineru).submit(any(), eq(CONFIGURED));
    }

    @Test
    void aRunThatLostItsLeaseSubmitsNothing() {
        when(parseOptions.override(DOCUMENT)).thenReturn(ParseOverride.NONE);
        when(parseOptions.recordOnRun(eq(RUN), anyString(), any())).thenReturn(false);

        // The worker treats the cancellation as a lost lease (or a shutdown) and gives the attempt up.
        assertThatThrownBy(() -> handler.execute(context(null)))
                .isInstanceOf(CancellationException.class)
                .hasMessageContaining("lost its lease");
        verify(mineru, never()).submit(any(), any());
        verify(mineru, never()).submit(any());
    }

    @Test
    void aResumedRunPollsItsTaskWithoutReadingOrRecordingOptions() {
        handler.execute(context("job_0"));

        verify(mineru).awaitCompletion(eq(new MineruTask("job_0", MINERU)), any(), any());
        verifyNoInteractions(parseOptions);
        verify(mineru, never()).submit(any(), any());
    }

    private static RunContext context(@Nullable String mineruTaskId) {
        return new RunContext(RUN, "worker-1", Step.PARSE_MINERU, 1,
                "peterbilt-trucks/service-manuals/operators-manual/v1/r1/", DOCUMENT, "operators-manual",
                "1637662017_conventional_operators_manual_2017.pdf", "pdf", 1, "sources/operators-manual.pdf",
                4_200_000L, "application/pdf", mineruTaskId, mineruTaskId == null ? null : MINERU, () -> true);
    }
}
