package net.peaxy.gata.intake.objectstore;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.BucketLocationConstraint;
import software.amazon.awssdk.services.s3.model.CreateBucketConfiguration;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * {@link ObjectStoreService} on the AWS SDK for Java v2. Works with AWS S3 and S3-compatible stores
 * such as MinIO; only standard S3 operations are used.
 */
@Service
@EnableConfigurationProperties(ObjectStoreProperties.class)
public class S3ObjectStoreService implements ObjectStoreService, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(S3ObjectStoreService.class);
    private static final int DELETE_BATCH = 1000; // S3 DeleteObjects limit

    private final ObjectStoreProperties props;
    private final S3Client s3;

    public S3ObjectStoreService(ObjectStoreProperties props) {
        this.props = props;
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(props.region()))
                .credentialsProvider(credentials(props))
                .forcePathStyle(props.pathStyleAccess())
                // SDK 2.30+ adds CRC checksums to every upload and checks them on every download by
                // default. Not every S3-compatible store supports them, so only use them when required.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
        if (props.endpoint() != null) {
            builder.endpointOverride(props.endpoint());
        }
        this.s3 = builder.build();
    }

    private static AwsCredentialsProvider credentials(ObjectStoreProperties props) {
        return props.hasStaticCredentials()
                ? StaticCredentialsProvider.create(AwsBasicCredentials.create(props.accessKey(), props.secretKey()))
                : DefaultCredentialsProvider.builder().build();
    }

    @Override
    public String bucket() {
        return props.bucket();
    }

    @Override
    public boolean bucketExists() {
        try {
            s3.headBucket(b -> b.bucket(bucket()));
            return true;
        } catch (NoSuchBucketException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw new ObjectStoreException("Cannot check bucket " + bucket() + ": " + describe(e), e);
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot reach object store for bucket " + bucket() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void createBucket() {
        try {
            s3.createBucket(b -> {
                b.bucket(bucket());
                // AWS rejects a location constraint for us-east-1 and requires one for every other region.
                if (!"us-east-1".equals(props.region())) {
                    b.createBucketConfiguration(CreateBucketConfiguration.builder()
                            .locationConstraint(BucketLocationConstraint.fromValue(props.region()))
                            .build());
                }
            });
            LOG.info("Created bucket {}", bucket());
        } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException e) {
            LOG.info("Bucket {} already exists", bucket());
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot create bucket " + bucket() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public StoredObject put(String key, Supplier<InputStream> opener, long length, String contentType) {
        // The SDK may open the content more than once (payload signing over plain HTTP reads it
        // once to sign and once to send; a retry reads it again). Each open gets a fresh digest,
        // and the digest of the last open is the one that matches what was stored.
        AtomicReference<MessageDigest> lastDigest = new AtomicReference<>();
        ContentStreamProvider provider = () -> {
            MessageDigest digest = sha256();
            lastDigest.set(digest);
            return new DigestInputStream(opener.get(), digest);
        };
        try {
            s3.putObject(b -> b.bucket(bucket()).key(key).contentType(contentType).contentLength(length),
                    RequestBody.fromContentProvider(provider, length, contentType));
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot upload " + key + ": " + e.getMessage(), e);
        }
        String sha256 = HexFormat.of().formatHex(lastDigest.get().digest());
        LOG.debug("Stored {} ({} bytes, sha256 {})", key, length, sha256);
        return new StoredObject(key, length, sha256);
    }

    @Override
    public StoredObject put(String key, Path file, String contentType) {
        try {
            long length = Files.size(file);
            return put(key, () -> {
                try {
                    return Files.newInputStream(file);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, length, contentType);
        } catch (IOException e) {
            throw new ObjectStoreException("Cannot read " + file + " for upload to " + key, e);
        }
    }

    @Override
    public void putBytes(String key, byte[] data, String contentType) {
        try {
            s3.putObject(b -> b.bucket(bucket()).key(key).contentType(contentType), RequestBody.fromBytes(data));
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot upload " + key + ": " + e.getMessage(), e);
        }
    }

    @Override
    public InputStream open(String key) {
        try {
            return s3.getObject(b -> b.bucket(bucket()).key(key), ResponseTransformer.toInputStream());
        } catch (NoSuchKeyException e) {
            throw new ObjectNotFoundException(key);
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot read " + key + ": " + e.getMessage(), e);
        }
    }

    @Override
    public long download(String key, Path target) {
        // ResponseTransformer.toFile fails if the file exists, so copy the stream instead.
        try (InputStream in = open(key)) {
            return Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new ObjectStoreException("Cannot download " + key + " to " + target, e);
        }
    }

    @Override
    public Optional<ObjectInfo> head(String key) {
        try {
            HeadObjectResponse r = s3.headObject(b -> b.bucket(bucket()).key(key));
            return Optional.of(new ObjectInfo(key, r.contentLength(), r.eTag(), r.lastModified()));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (S3Exception e) {
            // HEAD responses have no body, so a missing key can arrive as a plain 404.
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw new ObjectStoreException("Cannot read metadata of " + key + ": " + describe(e), e);
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot read metadata of " + key + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void copy(String sourceKey, String targetKey) {
        try {
            s3.copyObject(b -> b.sourceBucket(bucket()).sourceKey(sourceKey)
                    .destinationBucket(bucket()).destinationKey(targetKey));
        } catch (NoSuchKeyException e) {
            throw new ObjectNotFoundException(sourceKey);
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot copy " + sourceKey + " to " + targetKey + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void delete(String key) {
        try {
            s3.deleteObject(b -> b.bucket(bucket()).key(key));
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot delete " + key + ": " + e.getMessage(), e);
        }
    }

    @Override
    public int deletePrefix(String prefix) {
        if (prefix == null || prefix.isBlank() || prefix.equals("/") || !prefix.endsWith("/")) {
            throw new IllegalArgumentException("deletePrefix needs a non-empty prefix ending with '/': " + prefix);
        }
        int deleted = 0;
        List<ObjectIdentifier> batch = new ArrayList<>(DELETE_BATCH);
        try (Stream<ObjectInfo> objects = list(prefix)) {
            for (ObjectInfo object : (Iterable<ObjectInfo>) objects::iterator) {
                batch.add(ObjectIdentifier.builder().key(object.key()).build());
                if (batch.size() == DELETE_BATCH) {
                    deleted += deleteBatch(batch);
                    batch.clear();
                }
            }
        }
        if (!batch.isEmpty()) {
            deleted += deleteBatch(batch);
        }
        LOG.info("Deleted {} objects under {}", deleted, prefix);
        return deleted;
    }

    private int deleteBatch(List<ObjectIdentifier> keys) {
        try {
            DeleteObjectsResponse r = s3.deleteObjects(b -> b.bucket(bucket()).delete(d -> d.objects(keys).quiet(true)));
            if (r.hasErrors() && !r.errors().isEmpty()) {
                var first = r.errors().getFirst();
                throw new ObjectStoreException("Could not delete " + r.errors().size() + " objects, for example "
                        + first.key() + ": " + first.code() + " " + first.message());
            }
            return keys.size();
        } catch (SdkException e) {
            throw new ObjectStoreException("Cannot delete objects: " + e.getMessage(), e);
        }
    }

    @Override
    public Stream<ObjectInfo> list(String prefix) {
        // The paginator fetches further pages lazily while the stream is consumed, so a failure can
        // happen during iteration. The wrapper turns those into ObjectStoreException as well.
        Iterator<S3Object> pages = s3.listObjectsV2Paginator(b -> b.bucket(bucket()).prefix(prefix)).contents().iterator();
        Iterator<ObjectInfo> objects = new Iterator<>() {
            @Override
            public boolean hasNext() {
                try {
                    return pages.hasNext();
                } catch (SdkException e) {
                    throw new ObjectStoreException("Cannot list " + prefix + ": " + e.getMessage(), e);
                }
            }

            @Override
            public ObjectInfo next() {
                try {
                    return toInfo(pages.next());
                } catch (SdkException e) {
                    throw new ObjectStoreException("Cannot list " + prefix + ": " + e.getMessage(), e);
                }
            }
        };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(objects, Spliterator.ORDERED | Spliterator.NONNULL), false);
    }

    private static ObjectInfo toInfo(S3Object o) {
        return new ObjectInfo(o.key(), o.size(), o.eTag(), o.lastModified());
    }

    @Override
    @PreDestroy
    public void close() {
        s3.close();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String describe(S3Exception e) {
        String code = e.awsErrorDetails() == null ? null : e.awsErrorDetails().errorCode();
        return "HTTP " + e.statusCode() + (code == null ? "" : " " + code);
    }
}
