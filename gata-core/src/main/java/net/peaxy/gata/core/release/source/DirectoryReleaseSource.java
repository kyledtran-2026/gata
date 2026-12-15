package net.peaxy.gata.core.release.source;

import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseFormat;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.util.Hashes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Sideloaded packages: every {@code *.gata.zip} in a folder. Polled through {@link #available()}
 * rather than a file watcher, which works the same on local disks, network shares, and USB media.
 * A file that is not a readable release (still being copied, or another file) is skipped and logged.
 */
public final class DirectoryReleaseSource implements ReleaseSource {

    private static final Logger LOG = LoggerFactory.getLogger(DirectoryReleaseSource.class);

    private final Path folder;

    public DirectoryReleaseSource(Path folder) {
        this.folder = folder;
    }

    @Override
    public List<ReleaseRef> available() throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        List<ReleaseRef> refs = new ArrayList<>();
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(ReleaseFormat.FILE_SUFFIX)).toList()) {
                try (ReleasePackage pkg = ReleasePackage.open(file)) {
                    ReleaseManifest m = pkg.manifest();
                    refs.add(new ReleaseRef(m.releaseId(), m.name().toString(), m.sequence(), m.channel(), m.complete(),
                            m.createdAt(), m.formatVersion().toString(), m.embeddingSpace().fingerprint(), Files.size(file),
                            Hashes.sha256Hex(file), null));
                } catch (ReleaseException e) {
                    LOG.warn("Skipping {}: {}", file.getFileName(), e.getMessage());
                }
            }
        }
        refs.sort(Comparator.comparingInt(ReleaseRef::sequence));
        return refs;
    }

    @Override
    public Path fetch(ReleaseRef ref, Path dir) throws IOException {
        Path source = folder.resolve(ref.fileName());
        if (!Files.isRegularFile(source)) {
            throw new SyncFailure.NotFound("Package " + ref.fileName() + " in " + folder);
        }
        Files.createDirectories(dir);
        Path target = dir.resolve(ref.fileName());
        if (!target.equals(source)) {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
        String sha = Hashes.sha256Hex(target);
        if (!sha.equals(ref.sha256())) {
            if (!target.equals(source)) {
                Files.deleteIfExists(target);
            }
            throw new SyncFailure.HashMismatch(ref.releaseId(), ref.sha256(), sha);
        }
        return target;
    }
}
