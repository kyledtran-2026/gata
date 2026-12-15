package net.peaxy.gata.core.release.source;

import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.ReleaseJson;
import net.peaxy.gata.core.util.Hashes;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * GATA-IN's sync API as a {@link ReleaseSource}, with the JDK HTTP client (no library, as core's
 * model client).
 *
 * <p>A package is downloaded to {@code <file>.part}. When a download is cut off, the next fetch
 * asks for the rest with a Range request; the URL names one immutable package, so the parts fit.
 * The finished file is checked against the offered SHA-256 and only then renamed to its name, so a
 * package file in {@code dir} is always complete.
 */
public final class HttpReleaseSource implements ReleaseSource {

    private static final Logger LOG = LoggerFactory.getLogger(HttpReleaseSource.class);
    static final String SIGNATURE_HEADER = "X-Gata-Signature";

    private final SyncSettings settings;
    private final HttpClient http;

    public HttpReleaseSource(SyncSettings settings) {
        this(settings, HttpClient.newBuilder().connectTimeout(settings.timeout())
                .followRedirects(HttpClient.Redirect.NORMAL).build());
    }

    public HttpReleaseSource(SyncSettings settings, HttpClient http) {
        this.settings = settings;
        this.http = http;
    }

    /** A manifest with its signature, fetched before the package so channel, space and signature can be checked first. */
    public record ManifestEntry(byte[] manifest, Optional<byte[]> signature) {
    }

    @Override
    public List<ReleaseRef> available() throws IOException {
        String channels = settings.channels().stream()
                .map(c -> "channel=" + URLEncoder.encode(c.name(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpResponse<byte[]> r = send(request("/releases?" + channels).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        check(r.statusCode(), "Project " + settings.projectId(), r.body());
        return Arrays.asList(ReleaseJson.mapper().readValue(new String(r.body(), StandardCharsets.UTF_8), ReleaseRef[].class));
    }

    public ManifestEntry manifest(ReleaseRef ref) throws IOException {
        HttpResponse<byte[]> r = send(request("/releases/" + ref.releaseId() + "/manifest").GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        check(r.statusCode(), "Release " + ref.name(), r.body());
        Optional<byte[]> signature = r.headers().firstValue(SIGNATURE_HEADER).map(Base64.getDecoder()::decode);
        return new ManifestEntry(r.body(), signature);
    }

    @Override
    public Path fetch(ReleaseRef ref, Path dir) throws IOException {
        Files.createDirectories(dir);
        Path target = dir.resolve(ref.fileName());
        Path part = dir.resolve(ref.fileName() + ".part");
        long have = Files.exists(part) ? Files.size(part) : 0;
        if (have > ref.size()) {
            Files.delete(part);  // Not this package; start over.
            have = 0;
        }
        if (have < ref.size()) {
            download(ref, part, have);
        }
        String sha = Hashes.sha256Hex(part);
        if (!sha.equals(ref.sha256())) {
            Files.deleteIfExists(part);
            throw new SyncFailure.HashMismatch(ref.releaseId(), ref.sha256(), sha);
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return target;
    }

    private void download(ReleaseRef ref, Path part, long have) throws IOException {
        HttpRequest.Builder b = request("/releases/" + ref.releaseId() + "/package").GET();
        if (have > 0) {
            b.header("Range", "bytes=" + have + "-");
            LOG.info("Resuming release {} at byte {} of {}", ref.name(), have, ref.size());
        }
        HttpResponse<InputStream> r = send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = r.body()) {
            int status = r.statusCode();
            if (status == 416) {
                // The server does not have the part we think we have: start over once.
                Files.deleteIfExists(part);
                download(ref, part, 0);
                return;
            }
            check(status, "Release " + ref.name(), null);
            // 206 continues the part; 200 is the whole file, whatever was asked.
            boolean append = status == 206;
            try (OutputStream out = Files.newOutputStream(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING)) {
                body.transferTo(out);
            } catch (IOException e) {
                // The part stays; the next fetch resumes from where this one stopped.
                throw new SyncFailure.Unavailable("download of " + ref.name() + " was cut off", e);
            }
        }
    }

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(settings.uri(path)).timeout(settings.timeout().multipliedBy(10))
                .header("Authorization", "Bearer " + settings.key());
    }

    <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request, handler);
        } catch (IOException e) {
            throw new SyncFailure.Unavailable(request.uri().getPath() + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SyncFailure.Unavailable("interrupted", e);
        }
    }

    /** Maps a status to its failure; 2xx passes. */
    static void check(int status, String what, byte @Nullable [] body) {
        if (status >= 200 && status < 300) {
            return;
        }
        String detail = body == null ? "" : new String(body, 0, Math.min(body.length, 500), StandardCharsets.UTF_8);
        switch (status) {
            case 401 -> throw new SyncFailure.Unauthorized(detail);
            case 404 -> throw new SyncFailure.NotFound(what);
            default -> {
                if (status >= 400 && status < 500 && status != 408 && status != 429) {
                    throw new SyncFailure.Rejected(status, detail);
                }
                throw new SyncFailure.Unavailable("HTTP " + status + " " + detail, null);
            }
        }
    }

    /** The channels this source asks for. */
    public java.util.Set<Channel> channels() {
        return settings.channels();
    }
}
