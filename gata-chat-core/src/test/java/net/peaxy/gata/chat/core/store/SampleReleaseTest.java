package net.peaxy.gata.chat.core.store;

import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.release.ReleaseValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** The store tests start from packages a real loader would accept. */
class SampleReleaseTest {

    @Test
    void theSamplesAreValidReleases(@TempDir Path dir) throws IOException {
        for (SampleRelease sample : List.of(SampleRelease.small(UUID.randomUUID(), 1).withEvaluation(),
                SampleRelease.generated(UUID.randomUUID(), 20, 3, 16, 1))) {
            try (ReleasePackage pkg = ReleasePackage.open(sample.write(dir))) {
                ReleaseValidator.validate(pkg, ReleaseValidator.Settings.acceptAll());
            }
        }
    }
}
