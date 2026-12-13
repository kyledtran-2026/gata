package net.peaxy.gata.intake.config;

import net.peaxy.gata.intake.objectstore.ObjectStoreProperties;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Prepares the environment before any work starts. An exception here stops the application.
 * The workers start on ApplicationReadyEvent, which Spring publishes after all ApplicationRunners finish.
 */
@Component
public class EnvironmentInitializer implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(EnvironmentInitializer.class);

    private final ObjectStoreService store;
    private final ObjectStoreProperties props;
    private final String uploadTempDir;

    public EnvironmentInitializer(ObjectStoreService store, ObjectStoreProperties props,
                                  @Value("${spring.servlet.multipart.location:}") String uploadTempDir) {
        this.store = store;
        this.props = props;
        this.uploadTempDir = uploadTempDir;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        if (!store.bucketExists()) {
            if (!props.createBucket()) {
                throw new IllegalStateException("Bucket '" + store.bucket() + "' does not exist. Create it, "
                        + "or set gata.objectstore.create-bucket=true (development and tests only).");
            }
            store.createBucket();
        }
        LOG.info("Object store ready: bucket {}", store.bucket());

        // Tomcat does not create the multipart temp directory; uploads fail if it is missing.
        if (!uploadTempDir.isBlank()) {
            Files.createDirectories(Path.of(uploadTempDir));
        }
    }
}
