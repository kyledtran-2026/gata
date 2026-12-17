package net.peaxy.gata.chat.core.store;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleasePackage;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The loaded releases of every project, and which one each project searches.
 *
 * <p>Loading and switching are separate, because the evaluation set runs on a new release before any
 * user sees it (release-format.md section 8, steps 5 to 7). A release never changes once loaded.
 *
 * <p>The store holds what is searched and shown. Image and source files are in a {@code FileStore}; this
 * store records which release uses which of them, by package path and hash.
 */
public interface ReleaseStore {

    /**
     * Writes a release next to the ones already loaded, without switching to it. Searches of the
     * active release keep working meanwhile. A load that fails or is cut off leaves nothing behind.
     *
     * @param pkg a package whose signature and content were verified and whose canaries passed
     * @throws ChatException.Conflict       the release is already loaded, or another load of its project is running
     * @throws ReleaseException.Corrupt     the records and vectors do not match the manifest's counts
     * @throws ReleaseException.Unsupported this store cannot index vectors of the release's dimension
     */
    LoadedRelease load(ReleasePackage pkg) throws IOException;

    /**
     * Makes a loaded release its project's active one, in one step: a search sees the old release or
     * the new one, never both. The release active until now becomes the one to roll back to. Does
     * nothing when the release is active already.
     *
     * @throws ChatException.NotFound the release is not loaded
     */
    void activate(UUID releaseId);

    /**
     * Returns the project to its previous release. The release rolled back from stays loaded but is
     * not remembered as previous, so a second rollback fails instead of returning to it;
     * {@link #activate} does that on purpose.
     *
     * @return the release that is active now
     * @throws ChatException.NotFound the project is unknown
     * @throws ChatException.Conflict there is no previous release
     */
    LoadedRelease rollback(UUID projectId);

    /**
     * Deletes a loaded release and frees its space.
     *
     * @return the SHA-256 of each of its files that no loaded release uses any more, for the caller to
     *         delete from the {@code FileStore}
     * @throws ChatException.NotFound the release is not loaded
     * @throws ChatException.Conflict the release is active
     */
    Set<String> remove(UUID releaseId);

    /** Projects by name. */
    List<StoredProject> projects();

    /** The project's loaded releases, newest sequence first; empty for an unknown project. */
    List<LoadedRelease> releases(UUID projectId);

    /**
     * The project's active release, to search. Take it once per question and use it throughout, so a
     * switch in between cannot mix two releases in one answer.
     */
    Optional<ReleaseIndex> active(UUID projectId);

    /**
     * Any loaded release, active or not.
     *
     * @throws ChatException.NotFound the release is not loaded
     */
    ReleaseIndex index(UUID releaseId);
}
