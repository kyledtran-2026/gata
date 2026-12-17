package net.peaxy.gata.chat.onprem.files;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.files.FileStore;
import net.peaxy.gata.chat.onprem.setup.ObjectStoreProperties;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Release files in the bucket under {@code files/<sha256>}. The key is the content's hash, so writing
 * the same file twice is harmless and an interrupted load leaves nothing half written: S3 shows an
 * object only when all of it has arrived.
 */
@Component
public class S3FileStore implements FileStore {

    private static final String PREFIX = "files/";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    /** The most keys S3 takes in one delete request. */
    private static final int DELETE_BATCH = 1000;

    private final S3Client s3;
    private final String bucket;

    public S3FileStore(S3Client s3, ObjectStoreProperties props) {
        this.s3 = s3;
        this.bucket = props.bucket();
    }

    @Override
    public boolean contains(String sha256) {
        String key = key(sha256);
        return call(() -> {
            try {
                s3.headObject(b -> b.bucket(bucket).key(key));
                return true;
            } catch (S3Exception e) { // a HEAD answer has no body, so the status is all there is
                if (e.statusCode() == 404) {
                    return false;
                }
                throw e;
            }
        });
    }

    @Override
    public void put(String sha256, long size, Content content) {
        String key = key(sha256);
        // A content provider, not a stream: the SDK opens the file again when it repeats a request.
        RequestBody body = RequestBody.fromContentProvider(() -> {
            try {
                return content.open();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, size, "application/octet-stream");
        call(() -> s3.putObject(b -> b.bucket(bucket).key(key), body));
    }

    @Override
    public void delete(Collection<String> sha256s) {
        List<ObjectIdentifier> keys = sha256s.stream()
                .map(hash -> ObjectIdentifier.builder().key(key(hash)).build()).toList();
        for (int from = 0; from < keys.size(); from += DELETE_BATCH) {
            List<ObjectIdentifier> batch = new ArrayList<>(keys.subList(from, Math.min(from + DELETE_BATCH, keys.size())));
            DeleteObjectsResponse response = call(() ->
                    s3.deleteObjects(b -> b.bucket(bucket).delete(d -> d.objects(batch).quiet(true))));
            // The request succeeds even when single objects could not be deleted.
            if (response.hasErrors() && !response.errors().isEmpty()) {
                throw new IllegalStateException(response.errors().size() + " files could not be deleted from the bucket: "
                        + response.errors().getFirst().code());
            }
        }
    }

    private static String key(String sha256) {
        if (!SHA256.matcher(sha256).matches()) {
            throw new IllegalArgumentException("Not a SHA-256 in lower-case hex: " + sha256);
        }
        return PREFIX + sha256;
    }

    /** No answer and 5xx mean "try later"; a refusal such as 403 is a wrong setup and stays as it is. */
    private static <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (SdkClientException e) {
            throw new ChatException.Unavailable("The object store does not answer", e);
        } catch (S3Exception e) {
            if (e.statusCode() >= 500) {
                throw new ChatException.Unavailable("The object store does not answer", e);
            }
            throw e;
        }
    }
}
