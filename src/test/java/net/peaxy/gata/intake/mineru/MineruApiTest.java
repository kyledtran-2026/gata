package net.peaxy.gata.intake.mineru;

import net.peaxy.gata.intake.mineru.MineruApi.ErrorDetail;
import net.peaxy.gata.intake.mineru.MineruApi.FileDetail;
import net.peaxy.gata.intake.mineru.MineruApi.TaskDetail;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The MinerU 4 protocol rules: URLs MinerU reports are rebased onto the configured base, file
 * states map to GATA's, and errors read as "code: message". Values are as MinerU 4.4.5 sends them.
 */
class MineruApiTest {

    private static final URI BASE = URI.create("http://10.0.5.111:8000");

    @Test
    void reportedUrlsMoveToTheConfiguredBase() {
        // MinerU in Docker reports its own listening address, which GATA cannot reach.
        assertEquals(URI.create("http://10.0.5.111:8000/v1/files/file-7c97/content"),
                MineruApi.rebase(BASE, "http://0.0.0.0:8000/v1/files/file-7c97/content"));
        assertEquals(URI.create("http://10.0.5.111:8000/v1/tasks/job_6d1e/uploads/file-bea5"),
                MineruApi.rebase(BASE, "http://127.0.0.1:8765/v1/tasks/job_6d1e/uploads/file-bea5"));
        // A relative URL, and a signed query, are kept as they are.
        assertEquals(URI.create("http://10.0.5.111:8000/v1/files/f1/content?expires=1797120180&sig=ab%2Fcd"),
                MineruApi.rebase(BASE, "/v1/files/f1/content?expires=1797120180&sig=ab%2Fcd"));
    }

    @Test
    void aProxyPrefixInTheBaseIsKept() {
        URI proxied = URI.create("https://gpu.example.org/mineru");
        assertEquals(URI.create("https://gpu.example.org/mineru/v1/files/f1/content"),
                MineruApi.rebase(proxied, "http://mineru-api-gata:8000/v1/files/f1/content"));
    }

    @Test
    void aUrlOutsideTheApiIsAProtocolError() {
        assertThrows(MineruException.Protocol.class, () -> MineruApi.rebase(BASE, "http://elsewhere/download/f1"));
        assertThrows(MineruException.Protocol.class, () -> MineruApi.rebase(BASE, "http://bad host/v1/x"));
    }

    @Test
    void fileStatesMapToGataStates() {
        assertEquals(MineruTaskStatus.PENDING, MineruTaskStatus.parse("waiting-file"));
        assertEquals(MineruTaskStatus.PENDING, MineruTaskStatus.parse("pending"));
        assertEquals(MineruTaskStatus.PROCESSING, MineruTaskStatus.parse("running"));
        assertEquals(MineruTaskStatus.COMPLETED, MineruTaskStatus.parse("completed"));
        assertEquals(MineruTaskStatus.FAILED, MineruTaskStatus.parse("failed"));
        assertEquals(MineruTaskStatus.FAILED, MineruTaskStatus.parse("canceled"));
        // "processing" was MinerU 3's word; a server that sends it is not the version GATA expects.
        assertThrows(MineruException.Protocol.class, () -> MineruTaskStatus.parse("processing"));
    }

    @Test
    void errorsReadAsCodeAndMessage() {
        assertEquals("file_type_unsupported: Unsupported file type: unknown",
                MineruApi.errorText(new ErrorDetail("file_type_unsupported", "Unsupported file type: unknown")));
        assertEquals("parse_timeout", MineruApi.errorText(new ErrorDetail("parse_timeout", " ")));
        assertEquals("no reason given", MineruApi.errorText(null));
    }

    @Test
    void aTaskMustHaveExactlyOneFile() {
        FileDetail file = new FileDetail("f1", "completed", null, "/v1/files/f1/content", null);
        assertEquals(file, MineruApi.onlyFile(new TaskDetail("job_1", "completed", List.of(file), null), "job_1"));
        MineruException e = assertThrows(MineruException.Protocol.class,
                () -> MineruApi.onlyFile(new TaskDetail("job_1", "completed", List.of(), null), "job_1"));
        assertTrue(e.getMessage().contains("job_1"));
    }

    @Test
    void namesAreKeptToPlainAscii() {
        assertEquals("doc-0001.docx", MineruService.safeFilename("doc-0001.docx"));
        assertEquals("Pump_Manual__rev_C_.pdf", MineruService.safeFilename("Pump Manual (rev C).pdf"));
        assertEquals("document", MineruService.safeFilename(".."));
    }

    @Test
    void httpErrorsSayWhatToDoNext() {
        assertTrue(MineruService.httpError("x", 503, "", false) instanceof MineruException.Unavailable);
        assertTrue(MineruService.httpError("x", 429, "", false) instanceof MineruException.Unavailable);
        assertTrue(MineruService.httpError("x", 404, "", true) instanceof MineruException.TaskLost);
        assertTrue(MineruService.httpError("x", 410, "", true) instanceof MineruException.TaskLost);
        // An unsupported tier: MinerU will refuse it every time.
        assertTrue(MineruService.httpError("submit", 400,
                "{\"error\":{\"code\":\"invalid_request\",\"message\":\"Tier 'advanced' is not available\"}}", false)
                instanceof MineruException.Protocol);
    }
}
