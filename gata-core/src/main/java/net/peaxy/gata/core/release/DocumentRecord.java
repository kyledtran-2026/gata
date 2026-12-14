package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/**
 * A line of {@code data/documents.ndjson}: a released document version and how to cite it.
 *
 * @param version          the version number, part of every chunk's {@link ChunkKey}
 * @param runId            the run whose chunks are released
 * @param sourceUrl        link to the item in its source (Drive, Confluence, Jira); null for uploads
 * @param sourcePath       folder path or page breadcrumb in the source
 * @param parentDocumentId the page or issue an attachment belongs to
 * @param versionToken     the source's revision marker the version came from
 * @param required         gata_documents.release_required when the release was built
 * @param sourceFile       package path of the original file; null for a page with no file, cited by sourceUrl
 * @param pageFile         package path of the PDF the page indexes refer to; null without pages
 */
public record DocumentRecord(UUID id, int version, UUID versionId, UUID runId, String title,
                             @Nullable String sourceUrl, @Nullable String sourcePath,
                             @Nullable UUID parentDocumentId, @Nullable String versionToken,
                             @Nullable Instant sourceModifiedAt, @Nullable String contentType,
                             String originalFilename, @Nullable Integer pageCount, boolean required,
                             @Nullable String sourceFile, @Nullable String pageFile) {

    public DocumentRecord {
        Require.nonNull(id, "id");
        Require.positive(version, "version");
        Require.nonNull(versionId, "versionId");
        Require.nonNull(runId, "runId");
        Require.text(title, "title");
        Require.text(originalFilename, "originalFilename");
        if (pageCount != null) {
            Require.nonNegative(pageCount, "pageCount");
        }
        if (sourceFile != null) {
            PackagePaths.requireSafe(sourceFile);
        }
        if (pageFile != null) {
            PackagePaths.requireSafe(pageFile);
        }
        if (id.equals(parentDocumentId)) {
            throw new IllegalArgumentException("Document " + id + " is its own parent");
        }
    }
}
