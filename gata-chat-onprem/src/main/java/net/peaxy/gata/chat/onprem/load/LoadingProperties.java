package net.peaxy.gata.chat.onprem.load;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import net.peaxy.gata.core.release.Channel;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Which releases this install loads, and from where ({@code gata.chat.loading.*}).
 *
 * @param folder           folder searched for packages; empty turns the search off
 * @param scanInterval     time between two looks at the folder
 * @param retryInterval    wait before a package is tried again after a server did not answer
 * @param workDir          for the copy of a package while it loads; needs room for one package, and is
 *                         emptied of packages at startup, so it is never the folder itself. Empty
 *                         for a folder under the system's temporary one
 * @param trustedKeys      PEM files with the public keys whose signature this install accepts
 * @param requireSignature false also accepts unsigned releases; development only
 * @param channels         channels this install accepts
 * @param evaluationMargin how far a score may fall below the release's baseline without a warning
 * @param keepPrevious     releases kept per project besides the active one
 */
@Validated
@ConfigurationProperties("gata.chat.loading")
public record LoadingProperties(
        @Nullable Path folder,
        @NotNull @DefaultValue("30s") Duration scanInterval,
        @NotNull @DefaultValue("5m") Duration retryInterval,
        @Nullable Path workDir,
        @DefaultValue List<Path> trustedKeys,
        @DefaultValue("true") boolean requireSignature,
        @NotEmpty @DefaultValue("PRODUCTION") Set<Channel> channels,
        @DecimalMin("0") @DecimalMax("1") @DefaultValue("0.05") double evaluationMargin,
        @Min(1) @DefaultValue("1") int keepPrevious) {

    public LoadingProperties {
        folder = blankToNull(folder);
        workDir = blankToNull(workDir);
        if (workDir == null) {
            workDir = Path.of(System.getProperty("java.io.tmpdir"), "gata-chat-loading");
        }
        if (folder != null && folder.toAbsolutePath().normalize().equals(workDir.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("gata.chat.loading.work-dir must not be the release folder " + folder
                    + ": packages in the work directory are deleted after each load");
        }
    }

    private static @Nullable Path blankToNull(@Nullable Path path) {
        return path == null || path.toString().isBlank() ? null : path;
    }
}
