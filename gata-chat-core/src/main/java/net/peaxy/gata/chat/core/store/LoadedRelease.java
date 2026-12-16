package net.peaxy.gata.chat.core.store;

import net.peaxy.gata.core.release.ProjectRecord;
import net.peaxy.gata.core.release.ReleaseManifest;

import java.time.Instant;
import java.util.UUID;

/**
 * A release in the store, with everything a query needs to know about it: the embedding space and
 * query template, the project's query instruction, the rating scale and the evaluation baseline.
 *
 * <p>The project's settings belong to the release, not to the project, so a rollback also brings back
 * the query instruction the release was evaluated with.
 *
 * @param manifest the package's manifest with an empty {@code files} list: that list proves the
 *                 package complete, which is checked before loading, and can hold thousands of entries
 * @param project  {@code data/project.json}
 */
public record LoadedRelease(ReleaseManifest manifest, ProjectRecord project, Instant loadedAt) {

    public UUID id() {
        return manifest.releaseId();
    }

    public UUID projectId() {
        return project.id();
    }
}
