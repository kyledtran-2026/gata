package net.peaxy.gata.core.release.source;

import net.peaxy.gata.core.release.ReleaseJson;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Sends feedback bundles to GATA-IN's sync API. A bundle is deleted only after GATA-IN confirmed it;
 * GATA-IN stores a bundle or record sent twice once, so a send whose confirmation was lost is simply
 * sent again.
 */
public final class FeedbackSender {

    /** GATA-IN's answer: how many records were new and how many it had already. */
    public record Sent(String bundleId, int records, int newRecords, int alreadyImported) {
    }

    private final HttpReleaseSource http;

    public FeedbackSender(SyncSettings settings) {
        this(new HttpReleaseSource(settings));
    }

    public FeedbackSender(SyncSettings settings, HttpClient client) {
        this(new HttpReleaseSource(settings, client));
    }

    private FeedbackSender(HttpReleaseSource http) {
        this.http = http;
    }

    /**
     * Posts the bundle and deletes it once GATA-IN confirmed it.
     *
     * @throws SyncFailure.Rejected    GATA-IN refused the bundle (kept, for an operator to look at)
     * @throws SyncFailure.Unavailable try again later; the bundle is kept
     */
    public Sent sendAndDelete(Path bundle) throws IOException {
        HttpRequest request = http.request("/feedback")
                .header("Content-Type", "application/zip")
                .POST(HttpRequest.BodyPublishers.ofFile(bundle))
                .build();
        HttpResponse<byte[]> r = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        HttpReleaseSource.check(r.statusCode(), "Project", r.body());
        Sent sent = ReleaseJson.mapper().readValue(new String(r.body(), StandardCharsets.UTF_8), Sent.class);
        Files.delete(bundle);
        return sent;
    }
}
