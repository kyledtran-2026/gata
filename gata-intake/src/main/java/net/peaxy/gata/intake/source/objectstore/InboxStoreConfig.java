package net.peaxy.gata.intake.source.objectstore;

import net.peaxy.gata.intake.objectstore.ObjectStoreProperties;
import net.peaxy.gata.intake.objectstore.S3ObjectStoreService;
import net.peaxy.gata.intake.source.SourceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The inbox bucket on the same object store connection as GATA's bucket. One shared inbox bucket,
 * with a folder per customer and project, rather than a bucket per tenant: bucket counts are
 * limited per account, and per-folder access policies cover the isolation an inbox needs.
 */
@Configuration
public class InboxStoreConfig {

    private static final Logger LOG = LoggerFactory.getLogger(InboxStoreConfig.class);

    @Bean
    InboxStore inboxStore(ObjectStoreProperties storeProps, SourceProperties sourceProps) {
        String inbox = sourceProps.inbox().bucket();
        if (inbox.equals(storeProps.bucket())) {
            throw new IllegalStateException("gata.sources.inbox.bucket must differ from gata.objectstore.bucket ("
                    + inbox + "): the inbox holds what customers hand over, GATA's bucket what GATA manages");
        }
        return new InboxStore(new S3ObjectStoreService(storeProps.withBucket(inbox)));
    }

    /**
     * Creates the inbox bucket at startup where GATA's own bucket may be created (development).
     * Elsewhere a missing inbox is only logged: GATA runs without OBJECT_STORE sources, and creating
     * or syncing one reports the missing bucket.
     */
    @Bean
    ApplicationRunner inboxBucketCheck(InboxStore inbox, ObjectStoreProperties storeProps) {
        return args -> {
            if (inbox.store().bucketExists()) {
                LOG.info("Source inbox ready: bucket {}", inbox.bucket());
            } else if (storeProps.createBucket()) {
                inbox.store().createBucket();
            } else {
                LOG.warn("Source inbox bucket {} does not exist; OBJECT_STORE sources cannot be used until it is created",
                        inbox.bucket());
            }
        };
    }
}
