package net.peaxy.gata.chat.onprem.setup;

import jakarta.validation.constraints.NotBlank;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;

/**
 * The bucket with images and source files of loaded releases ({@code gata.chat.objectstore.*}).
 *
 * @param endpoint        S3 endpoint; empty for AWS S3
 * @param accessKey       empty to use the AWS default credential chain
 * @param pathStyleAccess {@code http://host/bucket/key}; needed for MinIO
 */
@Validated
@ConfigurationProperties("gata.chat.objectstore")
public record ObjectStoreProperties(
        @Nullable URI endpoint,
        @NotBlank @DefaultValue("us-east-1") String region,
        @NotBlank String bucket,
        @Nullable String accessKey,
        @Nullable String secretKey,
        @DefaultValue("true") boolean pathStyleAccess) {

    public ObjectStoreProperties {
        endpoint = endpoint == null || endpoint.toString().isBlank() ? null : endpoint;
        accessKey = accessKey == null || accessKey.isBlank() ? null : accessKey;
        secretKey = secretKey == null || secretKey.isBlank() ? null : secretKey;
        if ((accessKey == null) != (secretKey == null)) {
            throw new IllegalArgumentException("gata.chat.objectstore.access-key and secret-key must be set together");
        }
    }

    /** Never print the credentials. */
    @Override
    public String toString() {
        return "ObjectStoreProperties[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket + "]";
    }
}
