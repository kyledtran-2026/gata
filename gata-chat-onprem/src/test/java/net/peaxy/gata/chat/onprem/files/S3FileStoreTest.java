package net.peaxy.gata.chat.onprem.files;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.onprem.setup.ObjectStoreProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Against the development object store, in a bucket of its own. */
@Tag("integration")
@SpringBootTest(properties = {"gata.chat.dev-setup=true", "gata.chat.database.name=gata-chat-test",
        "gata.chat.objectstore.bucket=gata-chat-test", "gata.chat.models.startup-check.mode=OFF"})
class S3FileStoreTest {

    @Autowired
    S3FileStore files;
    @Autowired
    S3Client s3;

    private final byte[] content = ("page " + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
    private final String hash = sha256(content);

    @AfterEach
    void removeFile() {
        files.delete(List.of(hash));
    }

    @Test
    void aFileIsStoredOnceUnderItsHashAndDeleted() {
        assertThat(files.contains(hash)).isFalse();
        files.put(hash, content.length, () -> new ByteArrayInputStream(content));
        files.put(hash, content.length, () -> new ByteArrayInputStream(content));
        assertThat(files.contains(hash)).isTrue();
        assertThat(s3.getObjectAsBytes(b -> b.bucket("gata-chat-test").key("files/" + hash)).asByteArray())
                .isEqualTo(content);

        files.delete(List.of(hash, sha256("never stored".getBytes(StandardCharsets.UTF_8))));
        assertThat(files.contains(hash)).isFalse();
    }

    @Test
    void anythingButAHashIsRefused() {
        assertThatThrownBy(() -> files.contains("../manifest.json")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aStoreThatDoesNotAnswerIsUnavailable() {
        URI nowhere = URI.create("http://localhost:1");
        try (S3Client broken = S3Client.builder().endpointOverride(nowhere).region(Region.US_EAST_1)
                .credentialsProvider(AnonymousCredentialsProvider.create()).forcePathStyle(true).build()) {
            var store = new S3FileStore(broken, new ObjectStoreProperties(nowhere, "us-east-1", "any", null, null, true));
            assertThatThrownBy(() -> store.contains(hash)).isInstanceOf(ChatException.Unavailable.class);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
