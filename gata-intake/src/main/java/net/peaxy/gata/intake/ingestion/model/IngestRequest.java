package net.peaxy.gata.intake.ingestion.model;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * One item to ingest, from an upload or a sync. Everything but the content is known before the
 * content is read, so an unchanged item is settled without calling {@code content}.
 *
 * @param externalId       the source's id for the item, unique within the source
 * @param title            the item's name in its source; becomes gata_documents.original_filename
 * @param ext              lowercase extension deciding the document type
 * @param versionToken     the source's version token, or null when it has none (uploads): the
 *                         content hash then serves as the token, and the item is always read
 * @param parentExternalId the parent page or issue, for attachments
 * @param content          opens the content; called at most once per ingest, and only when needed
 * @param restoreManual    whether a document retired by hand is brought back: true for an upload,
 *                         which is a person's explicit act, false for a sync
 */
public record IngestRequest(UUID sourceId, String externalId, String title, String ext,
                            @Nullable String versionToken, @Nullable String link, @Nullable String path,
                            @Nullable String parentExternalId, @Nullable Instant modified,
                            Supplier<SourceContent> content, boolean incrementRun, boolean restoreManual) {

    public IngestRequest {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(content, "content");
        externalId = required(externalId, "externalId");
        title = required(title, "title");
        ext = required(ext, "ext").toLowerCase(Locale.ROOT);
        versionToken = blankToNull(versionToken);
        link = blankToNull(link);
        path = blankToNull(path);
        parentExternalId = blankToNull(parentExternalId);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
