package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.model.DocumentStatus;
import net.peaxy.gata.intake.ingestion.model.RetireReason;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request and response bodies of {@link SourceController}. */
public final class SourceApi {

    private SourceApi() {
    }

    /**
     * Body of POST /projects/{projectId}/sources and PUT /sources/{id}. PUT replaces every field;
     * {@code type} may be left out there but cannot change.
     *
     * @param secretRef    name of the environment variable holding the credential, never the credential
     * @param syncInterval ISO-8601 duration such as PT1H; null for manual syncs only
     */
    public record SourceRequest(@Nullable String type, @Nullable String name, @Nullable Map<String, Object> config,
                                @Nullable String secretRef, @Nullable String syncInterval) {
    }

    /** @param location where the source's items are, for people: for OBJECT_STORE the inbox folder to put files in */
    public record SourceView(UUID id, UUID projectId, SourceType type, String name, @Nullable String location,
                             Map<String, Object> config, @Nullable String secretRef, @Nullable String syncInterval,
                             @Nullable Instant nextSyncAt, boolean syncing, int activeDocuments, int retiredDocuments,
                             @Nullable SyncRow lastSync) {
    }

    /** 202 body of POST /sources/{id}/sync: follow the sync with GET /syncs/{syncId}. */
    public record SyncStarted(UUID syncId, UUID sourceId) {
    }

    /** Body of the document retire and restore endpoints. */
    public record DocumentState(UUID documentId, DocumentStatus status, @Nullable RetireReason retiredReason,
                                @Nullable Instant retiredAt, int descendantsChanged) {
    }

    /** Body of DELETE /documents/{id}. */
    public record Purged(UUID documentId, int documents, int runs, int objects, List<String> objectPrefixes) {
    }
}
