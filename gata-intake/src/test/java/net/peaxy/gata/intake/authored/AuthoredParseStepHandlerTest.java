package net.peaxy.gata.intake.authored;

import net.peaxy.gata.intake.ingestion.step.Steps;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListReader;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthoredParseStepHandlerTest {

    private static final String RUN = "acme/manuals/pump/v1/r1/";
    private static final String SOURCE = "acme/manuals/pump/v1/source/pump.md";
    private static final String MARKDOWN = "# Pump\n\nMount the pump.\n";

    private final ObjectStoreService store = mock(ObjectStoreService.class);
    private final JsonMapper json = JsonMapper.builder().build();

    private AuthoredParseStepHandler handler(long maxBytes) {
        return new AuthoredParseStepHandler(store, json, new AuthoredProperties(DataSize.ofBytes(maxBytes), 1_000_000));
    }

    private static RunContext ctx(String ext, long size, BooleanSupplier lease) {
        return new RunContext(UUID.randomUUID(), "worker-1", Steps.PARSE_AUTHORED, 1, RUN, UUID.randomUUID(), "pump", "Pump." + ext,
                ext, 1, SOURCE, size, "text/plain", null, null, lease);
    }

    private static RunContext ctx(String ext, long size) {
        return ctx(ext, size, () -> true);
    }

    private void source(String text) {
        when(store.open(SOURCE)).thenAnswer(i -> new ByteArrayInputStream(text.getBytes(UTF_8)));
    }

    @Test
    void markdownIsConvertedAndStoredUnderText() {
        source(MARKDOWN);

        StepResult r = handler(1_000).execute(ctx("md", MARKDOWN.length()));

        assertThat(r).isInstanceOfSatisfying(StepResult.Done.class, d -> assertThat(d.details())
                .containsEntry("format", "markdown")
                .containsEntry("charset", "UTF-8")
                .containsEntry("blocks", 2)
                .containsEntry("contentList", RUN + "text/pump_content_list_v2.json"));
        // The prefix is emptied first, so nothing of an earlier attempt remains next to the new list.
        InOrder order = inOrder(store);
        order.verify(store).deletePrefix(RUN + "text/");
        ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
        order.verify(store).putBytes(eq(RUN + "text/pump_content_list_v2.json"), bytes.capture(), eq("application/json"));
        ContentList list = ContentListReader.read(new ByteArrayInputStream(bytes.getValue()), json,
                ContentList.Origin.AUTHORED);
        assertThat(list.blockCount()).isEqualTo(2);
    }

    @Test
    void plainTextUsesTheTextConverter() {
        source("First paragraph.\n\nSecond paragraph.\n");

        StepResult r = handler(1_000).execute(ctx("txt", 36));

        assertThat(r).isInstanceOfSatisfying(StepResult.Done.class, d -> assertThat(d.details())
                .containsEntry("format", "text")
                .containsEntry("blocks", 2));
    }

    @Test
    void aCsvBecomesOneTableWithItsCharset() {
        source("Part,Qty\nA-100,2\nA-101,1\n");

        StepResult r = handler(1_000).execute(ctx("csv", 30));

        assertThat(r).isInstanceOfSatisfying(StepResult.Done.class, d -> assertThat(d.details())
                .containsEntry("format", "csv")
                .containsEntry("charset", "UTF-8")
                .containsEntry("sheets", 1)
                .containsEntry("tables", 1)
                .containsEntry("blocks", 1)
                .doesNotContainKey("skipped"));
    }

    @Test
    void aTsvIsSplitOnTabs() {
        source("Part\tNote\nA-100\tSeal, inner\n");

        StepResult r = handler(1_000).execute(ctx("tsv", 28));

        assertThat(r).isInstanceOfSatisfying(StepResult.Done.class, d -> assertThat(d.details())
                .containsEntry("format", "tsv")
                .containsEntry("tables", 1)
                .containsEntry("untyped", List.of("CSV")));
    }

    @Test
    void aCsvWithoutAHeaderFailsAndSaysWhy() {
        source("12,3.5\n14,4.0\n");

        StepResult r = handler(1_000).execute(ctx("csv", 14));

        assertThat(r).isInstanceOfSatisfying(StepResult.Fail.class, f -> assertThat(f.reason())
                .contains("has no table with a usable header")
                .contains("row 1 looks like data"));
        verify(store, never()).putBytes(anyString(), any(), anyString());
    }

    @Test
    void aWorkbookKeepsItsGoodSheetsAndNamesTheSkippedOnes() throws IOException {
        byte[] xlsx;
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet parts = wb.createSheet("Parts");
            parts.createRow(0).createCell(0).setCellValue("Part");
            parts.getRow(0).createCell(1).setCellValue("Qty");
            parts.createRow(1).createCell(0).setCellValue("A-100");
            parts.getRow(1).createCell(1).setCellValue(2);
            Sheet lookup = wb.createSheet("Lookup");
            lookup.createRow(0).createCell(0).setCellValue(1);
            lookup.getRow(0).createCell(1).setCellValue(2);
            lookup.createRow(1).createCell(0).setCellValue(3);
            lookup.getRow(1).createCell(1).setCellValue(4);
            wb.write(out);
            xlsx = out.toByteArray();
        }
        when(store.open(SOURCE)).thenAnswer(i -> new ByteArrayInputStream(xlsx));

        StepResult r = handler(1_000_000).execute(ctx("xlsx", xlsx.length));

        assertThat(r).isInstanceOfSatisfying(StepResult.Done.class, d -> {
            assertThat(d.details()).containsEntry("format", "xlsx").containsEntry("sheets", 2).containsEntry("tables", 1);
            assertThat(d.details().get("skipped")).asInstanceOf(InstanceOfAssertFactories.MAP).containsOnlyKeys("Lookup");
        });
    }

    @Test
    void aDamagedWorkbookFails() {
        source("this is not a workbook");

        StepResult r = handler(1_000).execute(ctx("xlsx", 22));

        assertThat(r).isInstanceOfSatisfying(StepResult.Fail.class,
                f -> assertThat(f.reason()).contains("The workbook cannot be read"));
    }

    @Test
    void aFileOverTheLimitFailsWithoutBeingRead() {
        StepResult r = handler(10).execute(ctx("md", 11));

        assertThat(r).isInstanceOfSatisfying(StepResult.Fail.class,
                f -> assertThat(f.reason()).contains("gata.authored.max-bytes"));
        verify(store, never()).open(any());
    }

    @Test
    void aFileWithoutTextFails() {
        source("\n\n   \n");

        StepResult r = handler(1_000).execute(ctx("md", 6));

        assertThat(r).isInstanceOfSatisfying(StepResult.Fail.class, f -> assertThat(f.reason()).contains("has no text"));
        verify(store, never()).putBytes(anyString(), any(), anyString());
    }

    @Test
    void anExtensionWithoutConverterFails() {
        StepResult r = handler(1_000).execute(ctx("pdf", 100)); // the size check comes after, so no source is read

        assertThat(r).isInstanceOfSatisfying(StepResult.Fail.class, f -> assertThat(f.reason()).contains(".pdf"));
    }

    @Test
    void aMissingSourceFails() {
        when(store.open(SOURCE)).thenThrow(ObjectNotFoundException.class);

        assertThat(handler(1_000).execute(ctx("md", 10))).isInstanceOf(StepResult.Fail.class);
    }

    @Test
    void anObjectStoreErrorRetries() {
        source(MARKDOWN);
        doThrow(ObjectStoreException.class).when(store).putBytes(anyString(), any(), anyString());

        assertThat(handler(1_000).execute(ctx("md", MARKDOWN.length()))).isInstanceOf(StepResult.Retry.class);
    }

    @Test
    void aLostLeaseStopsBeforeAnythingIsWritten() {
        source(MARKDOWN);

        assertThatThrownBy(() -> handler(1_000).execute(ctx("md", MARKDOWN.length(), () -> false)))
                .isInstanceOf(CancellationException.class);
        verify(store, never()).deletePrefix(anyString());
    }
}
