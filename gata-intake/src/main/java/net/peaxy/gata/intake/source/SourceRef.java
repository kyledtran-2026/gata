package net.peaxy.gata.intake.source;

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.time.Instant;
import java.util.Locale;

/**
 * What a source says an item is, before anything is downloaded.
 *
 * @param externalId       the source's id for the item, unique within the source
 * @param title            the item's name in its source
 * @param ext              lowercase extension of the file the connector delivers (an exported Google
 *                         Doc is "docx", a Confluence page "html", a Jira issue "md")
 * @param versionToken     changes whenever the item changes; an unchanged token means no download
 * @param link             the item in its source, for citations; null where the source has no links
 * @param path             folder path or page breadcrumb, for citations
 * @param parentExternalId the page or issue an attachment belongs to; listed before the attachment
 * @param modified         when the source says the item last changed
 */
public record SourceRef(String externalId, String title, String ext, String versionToken,
                        @Nullable URI link, @Nullable String path, @Nullable String parentExternalId,
                        @Nullable Instant modified) {

    public SourceRef {
        if (externalId == null || externalId.isBlank()) {
            throw new IllegalArgumentException("externalId is required");
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("title is required for " + externalId);
        }
        if (versionToken == null || versionToken.isBlank()) {
            throw new IllegalArgumentException("versionToken is required for " + externalId);
        }
        ext = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
    }
}
