package net.peaxy.gata.intake.release;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * {@code gata.release.*}.
 *
 * @param prefix           object store prefix of release packages in GATA's bucket
 * @param maxEdge          longest edge, in pixels, of images in a package; larger ones are scaled down
 * @param imageQuality     JPEG quality (0..1) of scaled JPEG images
 * @param signingKey       PKCS#8 PEM private key (RELEASE_SIGNING_KEY); unset means unsigned releases
 * @param signingPublicKey its X.509 PEM public key (RELEASE_SIGNING_PUBLIC_KEY)
 * @param workDir          where packages are written before upload; the system temp folder when unset
 */
@ConfigurationProperties("gata.release")
public record ReleaseProperties(String prefix, int maxEdge, double imageQuality, @Nullable Path signingKey,
                                @Nullable Path signingPublicKey, @Nullable Path workDir) {

    public ReleaseProperties {
        prefix = prefix == null || prefix.isBlank() ? "releases/" : (prefix.endsWith("/") ? prefix : prefix + "/");
        maxEdge = maxEdge <= 0 ? 1600 : maxEdge;
        imageQuality = imageQuality <= 0 || imageQuality > 1 ? 0.85 : imageQuality;
        // An unset environment variable binds as an empty path; it means "not configured".
        signingKey = blank(signingKey);
        signingPublicKey = blank(signingPublicKey);
        workDir = blank(workDir);
        if ((signingKey == null) != (signingPublicKey == null)) {
            throw new IllegalArgumentException("Set both gata.release.signing-key and gata.release.signing-public-key, "
                    + "or neither for unsigned releases");
        }
    }

    private static @Nullable Path blank(@Nullable Path p) {
        return p == null || p.toString().isBlank() ? null : p;
    }
}
