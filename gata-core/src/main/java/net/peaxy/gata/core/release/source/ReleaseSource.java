package net.peaxy.gata.core.release.source;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Where GATA-CHAT gets releases: a folder of sideloaded packages, or GATA-IN's sync API. A source
 * hands over a local package file whose SHA-256 matches what it offered; loading (signature,
 * validation, canaries) is the same whichever source the file came from.
 */
public interface ReleaseSource {

    /** The releases offered now, by sequence. */
    List<ReleaseRef> available() throws IOException;

    /**
     * A local copy of the release's package in {@code dir}, checked against {@link ReleaseRef#sha256()}.
     *
     * @throws SyncFailure.HashMismatch when the file is not the one offered; nothing is left behind
     */
    Path fetch(ReleaseRef ref, Path dir) throws IOException;
}
