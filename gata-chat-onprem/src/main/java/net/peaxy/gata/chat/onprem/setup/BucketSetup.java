package net.peaxy.gata.chat.onprem.setup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Makes sure the bucket exists: creates it in development, stops startup elsewhere. */
@Component
@Order(1)
public class BucketSetup implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(BucketSetup.class);

    private final S3Client s3;
    private final String bucket;
    private final boolean devSetup;

    public BucketSetup(S3Client s3, ObjectStoreProperties props,
                       @Value("${gata.chat.dev-setup:false}") boolean devSetup) {
        this.s3 = s3;
        this.bucket = props.bucket();
        this.devSetup = devSetup;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!exists()) {
            if (!devSetup) {
                throw new IllegalStateException("Bucket '" + bucket + "' does not exist. Create it, "
                        + "or set GATA_CHAT_DEV_SETUP=true (development only).");
            }
            s3.createBucket(b -> b.bucket(bucket));
            LOG.info("Created bucket {}", bucket);
        }
        LOG.info("Object store ready: bucket {}", bucket);
    }

    private boolean exists() {
        try {
            s3.headBucket(b -> b.bucket(bucket));
            return true;
        } catch (S3Exception e) { // NoSuchBucketException is one
            if (e.statusCode() == 404) {
                return false;
            }
            throw e;
        }
    }
}
