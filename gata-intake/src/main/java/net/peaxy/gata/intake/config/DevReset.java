package net.peaxy.gata.intake.config;

import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.objectstore.ObjectStoreProperties;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Development only: empties the bucket, drops everything in the database, and rebuilds the database
 * from the migrations, so the application starts as on a fresh install.
 *
 * <p>Guards, because it deletes every customer's data: the {@code dev} profile, {@code gata.dev.reset=true},
 * and {@code gata.objectstore.create-bucket=true}, which already marks a bucket that GATA owns
 * (development and tests); a bucket provisioned for a deployment is never emptied. Set the switch for
 * one start, then remove it, or every restart starts over.
 *
 * <p>It runs as Flyway's migration strategy, which Spring Boot calls while the context starts: before
 * any ApplicationRunner and before the workers start on ApplicationReadyEvent, so nothing reads or
 * writes either store yet. The bucket is emptied first: if the object store is unreachable the start
 * fails before the database is touched, instead of leaving files for runs that no longer exist.
 *
 * <p>The bucket is emptied through {@link ObjectStoreService#deletePrefix} per top-level folder, so its
 * refusal of an empty prefix stays in force for every other caller. The bucket itself is kept;
 * {@code EnvironmentInitializer} creates it when it does not exist yet.
 */
@Configuration(proxyBeanMethods = false)
@Profile("dev")
@ConditionalOnBooleanProperty(name = "gata.dev.reset")
class DevReset {

    private static final Logger LOG = LoggerFactory.getLogger(DevReset.class);

    /** Flyway refuses clean() unless enabled; enabled only while this configuration is active. */
    @Bean
    FlywayConfigurationCustomizer allowClean() {
        return configuration -> configuration.cleanDisabled(false);
    }

    @Bean
    FlywayMigrationStrategy resetThenMigrate(ObjectStoreService store, ObjectStoreProperties props) {
        return flyway -> {
            int objects = emptyBucket(store, props);
            String[] schemas = flyway.getConfiguration().getSchemas();
            // reset-gata.ps1 / reset-gata.sh look for "gata.dev.reset: deleted" to confirm the reset ran.
            LOG.warn("gata.dev.reset: deleted {} objects from bucket {}; dropping every object in {}",
                    objects, store.bucket(), schemas.length == 0
                            ? "the connection's default schema"
                            : "schema(s) " + String.join(", ", schemas));
            flyway.clean();
            flyway.migrate();
        };
    }

    /** Deletes every object in the bucket and returns how many there were; 0 when the bucket does not exist. */
    static int emptyBucket(ObjectStoreService store, ObjectStoreProperties props) {
        if (!props.createBucket()) {
            throw new IllegalStateException("gata.dev.reset empties bucket '" + store.bucket()
                    + "' and is allowed only with gata.objectstore.create-bucket=true, which marks a bucket GATA owns");
        }
        if (!store.bucketExists()) {
            return 0;
        }
        Set<String> folders = new TreeSet<>();
        List<String> topLevel = new ArrayList<>();
        try (Stream<ObjectInfo> objects = store.list("")) {
            objects.map(ObjectInfo::key).forEach(key -> {
                int slash = key.indexOf('/');
                if (slash > 0) {
                    folders.add(key.substring(0, slash + 1)); // "acme-1a2b3c4d/", "_staging/", "_exports/"
                } else {
                    topLevel.add(key);                        // a file at the root, or a key starting with "/"
                }
            });
        }
        int deleted = 0;
        for (String folder : folders) {
            deleted += store.deletePrefix(folder);
        }
        for (String key : topLevel) {
            store.delete(key);
            deleted++;
        }
        return deleted;
    }
}