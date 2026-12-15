package net.peaxy.gata.core.release.source;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.util.Hashes;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The sync client against a JDK HttpServer that plays GATA-IN's sync API. */
class HttpReleaseSourceTest {

    static final UUID PROJECT = UUID.fromString("0194f2c3-0000-7000-8000-000000000002");
    static final UUID RELEASE = UUID.fromString("0194f2c3-0000-7000-8000-000000000003");
    static final String KEY = "gsk_" + "A".repeat(43);

    /** A fake GATA-IN: one release, a package that can be cut off once, and a feedback endpoint. */
    static final class FakeGataIn implements AutoCloseable {

        final HttpServer server;
        final byte[] pkg = new byte[300_000];
        volatile byte[] served;
        final AtomicInteger cutOnce = new AtomicInteger(-1);
        final AtomicReference<String> lastRange = new AtomicReference<>();
        final AtomicInteger feedbackPosts = new AtomicInteger();

        FakeGataIn() throws IOException {
            new Random(1).nextBytes(pkg);
            served = pkg;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            String base = "/api/v1/sync/projects/" + PROJECT;
            server.createContext(base + "/releases", this::releases);
            server.createContext(base + "/feedback", x -> { if (!("Bearer " + KEY).equals(x.getRequestHeaders().getFirst("Authorization"))) { reply(x, 401, new byte[0]); return; } feedback(x); });
            server.start();
        }

        URI url() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        }

        String listJson() {
            return """
                    [{"releaseId":"%s","name":"acme-1/manuals-1/r3","sequence":3,"channel":"QA","complete":true,
                      "createdAt":"2026-12-15T18:04:11Z","formatVersion":"1.0.0","spaceFingerprint":"%s",
                      "size":%d,"sha256":"%s","keyId":null,"addedLater":1}]
                    """.formatted(RELEASE, "5".repeat(64), pkg.length, Hashes.sha256Hex(pkg)).replace("\n", "");
        }

        void releases(HttpExchange x) throws IOException {
            if (!("Bearer " + KEY).equals(x.getRequestHeaders().getFirst("Authorization"))) {
                reply(x, 401, "{\"detail\":\"A valid sync key is required\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String path = x.getRequestURI().getPath();
            if (path.endsWith("/releases")) {
                reply(x, 200, listJson().getBytes(StandardCharsets.UTF_8));
            } else if (path.endsWith("/manifest")) {
                x.getResponseHeaders().add("X-Gata-Signature", java.util.Base64.getEncoder().encodeToString("{\"sig\":1}".getBytes()));
                reply(x, 200, "{\"format\":\"gata-release\"}".getBytes(StandardCharsets.UTF_8));
            } else if (path.endsWith("/package")) {
                packageBody(x);
            } else {
                reply(x, 404, new byte[0]);
            }
        }

        void packageBody(HttpExchange x) throws IOException {
            String range = x.getRequestHeaders().getFirst("Range");
            lastRange.set(range);
            int from = range == null ? 0 : Integer.parseInt(range.replaceAll("bytes=(\\d+)-", "$1"));
            byte[] rest = Arrays.copyOfRange(served, from, served.length);
            x.getResponseHeaders().add("Content-Type", "application/zip");
            x.sendResponseHeaders(range == null ? 200 : 206, rest.length);
            try (OutputStream out = x.getResponseBody()) {
                int cut = cutOnce.getAndSet(-1);
                out.write(rest, 0, cut >= 0 ? cut : rest.length);
                out.flush();
                if (cut >= 0) {
                    x.getHttpContext().getServer();  // Close without the rest: the client sees a cut connection.
                    x.close();
                }
            }
        }

        void feedback(HttpExchange x) throws IOException {
            x.getRequestBody().readAllBytes();
            feedbackPosts.incrementAndGet();
            reply(x, 200, "{\"bundleId\":\"b1\",\"projectId\":\"p\",\"records\":3,\"newRecords\":2,\"alreadyImported\":1}"
                    .getBytes(StandardCharsets.UTF_8));
        }

        static void reply(HttpExchange x, int status, byte[] body) throws IOException {
            x.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                try (OutputStream out = x.getResponseBody()) {
                    out.write(body);
                }
            }
            x.close();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    static SyncSettings settings(URI url, String key) {
        return new SyncSettings(url, PROJECT, key, Set.of(Channel.QA), Duration.ofSeconds(5));
    }

    @Test
    void listsAndDownloadsAPackage() throws Exception {
        try (FakeGataIn gataIn = new FakeGataIn()) {
            HttpReleaseSource source = new HttpReleaseSource(settings(gataIn.url(), KEY));
            List<ReleaseRef> refs = source.available();
            assertEquals(1, refs.size());
            assertEquals("acme-1.manuals-1.r3.gata.zip", refs.getFirst().fileName());
            HttpReleaseSource.ManifestEntry m = source.manifest(refs.getFirst());
            assertTrue(m.signature().isPresent());
            Path dir = Files.createTempDirectory("sync");
            Path file = source.fetch(refs.getFirst(), dir);
            assertArrayEquals(gataIn.pkg, Files.readAllBytes(file));
            assertFalse(Files.exists(dir.resolve(file.getFileName() + ".part")));
        }
    }

    @Test
    void aCutDownloadResumesWhereItStopped() throws Exception {
        try (FakeGataIn gataIn = new FakeGataIn()) {
            HttpReleaseSource source = new HttpReleaseSource(settings(gataIn.url(), KEY));
            ReleaseRef ref = source.available().getFirst();
            Path dir = Files.createTempDirectory("sync");
            gataIn.cutOnce.set(100_000);
            assertThrows(SyncFailure.Unavailable.class, () -> source.fetch(ref, dir));
            long have = Files.size(dir.resolve(ref.fileName() + ".part"));
            assertTrue(have > 0 && have < ref.size(), "kept " + have);
            Path file = source.fetch(ref, dir);
            assertEquals("bytes=" + have + "-", gataIn.lastRange.get());
            assertArrayEquals(gataIn.pkg, Files.readAllBytes(file));
        }
    }

    @Test
    void aPackageThatIsNotTheOfferedOneLeavesNothingBehind() throws Exception {
        try (FakeGataIn gataIn = new FakeGataIn()) {
            HttpReleaseSource source = new HttpReleaseSource(settings(gataIn.url(), KEY));
            ReleaseRef ref = source.available().getFirst();
            byte[] tampered = gataIn.pkg.clone();
            tampered[12345] ^= 1;
            gataIn.served = tampered;
            Path dir = Files.createTempDirectory("sync");
            assertThrows(SyncFailure.HashMismatch.class, () -> source.fetch(ref, dir));
            try (var files = Files.list(dir)) {
                assertEquals(0, files.count());
            }
        }
    }

    @Test
    void aWrongKeyIsUnauthorized() throws Exception {
        try (FakeGataIn gataIn = new FakeGataIn()) {
            HttpReleaseSource source = new HttpReleaseSource(settings(gataIn.url(), "gsk_" + "B".repeat(43)));
            SyncFailure.Unauthorized e = assertThrows(SyncFailure.Unauthorized.class, source::available);
            assertTrue(e.getMessage().contains("sync key"), e.getMessage());
        }
    }

    @Test
    void anUnreachableServerIsUnavailable() {
        HttpReleaseSource source = new HttpReleaseSource(settings(URI.create("http://127.0.0.1:1/"), KEY));
        assertThrows(SyncFailure.Unavailable.class, source::available);
    }

    @Test
    void feedbackIsDeletedOnlyOnceConfirmed() throws Exception {
        try (FakeGataIn gataIn = new FakeGataIn()) {
            Path bundle = Files.write(Files.createTempFile("feedback", ".gata.zip"), new byte[]{1, 2, 3});
            FeedbackSender.Sent sent = new FeedbackSender(settings(gataIn.url(), KEY)).sendAndDelete(bundle);
            assertEquals(2, sent.newRecords());
            assertFalse(Files.exists(bundle));

            Path kept = Files.write(Files.createTempFile("feedback", ".gata.zip"), new byte[]{1});
            assertThrows(SyncFailure.Unauthorized.class,
                    () -> new FeedbackSender(settings(gataIn.url(), "gsk_" + "C".repeat(43))).sendAndDelete(kept));
            assertTrue(Files.exists(kept), "a refused bundle is kept");
        }
    }

    @Test
    void settingsNeverPrintTheKey() {
        String text = settings(URI.create("http://x/"), KEY).toString();
        assertFalse(text.contains(KEY), text);
    }
}
