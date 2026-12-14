package net.peaxy.gata.intake.objectstore;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;

/**
 * Object store settings ({@code gata.objectstore.*}).
 *
 * @param endpoint        S3 endpoint; leave empty for AWS S3 (the SDK then uses the regional endpoint)
 * @param accessKey       leave empty to use the AWS default credential chain (for example an IAM role)
 * @param createBucket    create the bucket at startup if it is missing (development and tests only)
 * @param pathStyleAccess {@code http://host/bucket/key} instead of {@code http://bucket.host/key}; needed for MinIO
 */
@Validated
@ConfigurationProperties("gata.objectstore")
public record ObjectStoreProperties(
        URI endpoint,
        @NotBlank @DefaultValue("us-east-1") String region,
        @NotBlank String bucket,
        @DefaultValue("false") boolean createBucket,
        String accessKey,
        String secretKey,
        @DefaultValue("true") boolean pathStyleAccess,
        @NotBlank @DefaultValue("_staging/") String stagingPrefix,
        @NotBlank @DefaultValue("_exports/") String exportPrefix,
        @NotNull @DefaultValue("24h") Duration stagingMaxAge) {

    public ObjectStoreProperties {
        endpoint = endpoint == null || endpoint.toString().isBlank() ? null : endpoint;
        accessKey = accessKey == null || accessKey.isBlank() ? null : accessKey;
        secretKey = secretKey == null || secretKey.isBlank() ? null : secretKey;
        if ((accessKey == null) != (secretKey == null)) {
            throw new IllegalArgumentException("gata.objectstore.access-key and secret-key must be set together");
        }
        stagingPrefix = withSlash(stagingPrefix);
        exportPrefix = withSlash(exportPrefix);
    }

    /** True when static keys are configured; otherwise the AWS default credential chain is used. */
    public boolean hasStaticCredentials() {
        return accessKey != null;
    }

    /** The same connection and credentials for another bucket, such as the source inbox. */
    public ObjectStoreProperties withBucket(String otherBucket) {
        return new ObjectStoreProperties(endpoint, region, otherBucket, createBucket, accessKey, secretKey,
                pathStyleAccess, stagingPrefix, exportPrefix, stagingMaxAge);
    }

    private static String withSlash(String prefix) {
        return prefix == null || prefix.endsWith("/") ? prefix : prefix + "/";
    }

    /** Never print the secret key. */
    @Override
    public String toString() {
        return "ObjectStoreProperties[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket
                + ", createBucket=" + createBucket + ", accessKey=" + accessKey
                + ", secretKey=" + (secretKey == null ? null : "******") + ", pathStyleAccess=" + pathStyleAccess + "]";
    }
}
