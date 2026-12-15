package net.peaxy.gata.intake.feedback;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.util.List;

/**
 * {@code gata.feedback.*}.
 *
 * @param maxSize          largest bundle accepted, in bytes (50 MB)
 * @param trustedKeys      PEM public keys of GATA-CHAT installs whose signed bundles are accepted
 * @param requireSignature refuse unsigned bundles; false while installs do not sign
 */
@ConfigurationProperties("gata.feedback")
public record FeedbackProperties(long maxSize, List<Path> trustedKeys, boolean requireSignature) {

    public FeedbackProperties {
        maxSize = maxSize <= 0 ? 50L * 1024 * 1024 : maxSize;
        trustedKeys = trustedKeys == null ? List.of()
                : trustedKeys.stream().filter(p -> p != null && !p.toString().isBlank()).toList();
    }
}
