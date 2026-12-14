package net.peaxy.gata.intake.source.objectstore;

import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.ingestion.model.SourceContent;
import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.source.Globs;
import net.peaxy.gata.intake.source.SourceConfig;
import net.peaxy.gata.intake.source.SourceConnector;
import net.peaxy.gata.intake.source.SourceException;
import net.peaxy.gata.intake.source.SourceRef;
import net.peaxy.gata.intake.source.SourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Files placed in the project's folder of the source inbox bucket (source type OBJECT_STORE).
 *
 * <p>Each project's folder is {@code <customer object name>/<project object name>/} in the inbox
 * bucket, the same names GATA's own bucket uses. A source cannot reach outside its project's
 * folder, so an access policy per folder is enough to keep customers apart.
 *
 * <p>Config, all optional: {@code prefix}, a subfolder of the project's folder (for example
 * {@code manuals/}), so one project can have several sources; {@code include} and {@code exclude},
 * glob lists matched against the key below the source's folder ({@link Globs}).
 *
 * <p>An item is an object. Its external id is its key below the source's folder, and its version
 * token comes from the listing (ETag and size), so an unchanged object is never downloaded.
 * Folder markers (keys ending in {@code /}), hidden names (a segment starting with a dot) and
 * Office lock files ({@code ~$...}) are skipped.
 */
@Component
public class ObjectStoreConnector implements SourceConnector {

    private final InboxStore inbox;

    public ObjectStoreConnector(InboxStore inbox) {
        this.inbox = inbox;
    }

    /** A validated config: the source's folder in the inbox bucket and its selector. */
    private record Folder(String prefix, Predicate<String> selected) {
    }

    @Override
    public SourceType type() {
        return SourceType.OBJECT_STORE;
    }

    @Override
    public void validate(SourceConfig config) {
        folder(config);
        if (!inbox.store().bucketExists()) {
            throw new SourceException.Misconfigured("The source inbox bucket " + inbox.bucket() + " does not exist");
        }
    }

    @Override
    public Stream<SourceRef> list(SourceConfig config) {
        Folder folder = folder(config);
        List<SourceRef> refs = new ArrayList<>();
        // A listing error propagates and fails the sync before anything is retired.
        try (Stream<ObjectInfo> objects = inbox.store().list(folder.prefix())) {
            objects.forEach(o -> {
                String relative = o.key().substring(folder.prefix().length());
                if (!relative.isEmpty() && !relative.endsWith("/") && !skipped(relative) && folder.selected().test(relative)) {
                    refs.add(ref(relative, o));
                }
            });
        }
        refs.sort(Comparator.comparing(SourceRef::externalId));
        return refs.stream();
    }

    @Override
    public SourceContent fetch(SourceConfig config, SourceRef ref) {
        String key = folder(config).prefix() + ref.externalId();
        ObjectInfo info = inbox.store().head(key)
                .orElseThrow(() -> new SourceException.FetchFailed(key + " is no longer in bucket " + inbox.bucket(), null));
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("bucket", inbox.bucket());
        metadata.put("key", key);
        metadata.put("eTag", info.eTag());
        metadata.put("lastModified", info.lastModified() == null ? null : info.lastModified().toString());
        return new SourceContent(info.size(), () -> {
            try {
                return inbox.store().open(key);
            } catch (ObjectNotFoundException e) {
                throw new SourceException.FetchFailed(key + " was removed from bucket " + inbox.bucket(), e);
            }
        }, metadata);
    }

    /** {@code s3://<inbox bucket>/<customer>/<project>/<prefix>}: where to put the files. */
    @Override
    public String location(SourceConfig config) {
        return "s3://" + inbox.bucket() + "/" + folder(config).prefix();
    }

    // ---------------------------------------------------------------- config

    private static Folder folder(SourceConfig config) {
        String base = ObjectKeys.projectPrefix(config.project().customerObjectName(), config.project().projectObjectName());
        return new Folder(base + subfolder(config.string("prefix")),
                Globs.selector(config.strings("include"), config.strings("exclude"), "objectStore"));
    }

    /** The optional subfolder, normalized to "a/b/" or "": relative, no empty, "." or ".." segments. */
    private static String subfolder(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String s = value.strip().replace('\\', '/');
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        for (String segment : s.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new SourceException.Misconfigured("config.prefix must be a folder below the project's inbox folder, "
                        + "without empty, \".\" or \"..\" parts: " + value);
            }
        }
        return s.isEmpty() ? "" : s + "/";
    }

    // ---------------------------------------------------------------- items

    private static SourceRef ref(String relative, ObjectInfo o) {
        int slash = relative.lastIndexOf('/');
        String name = relative.substring(slash + 1);
        return new SourceRef(relative, name, FileNames.extension(name), token(o), null,
                slash < 0 ? null : relative.substring(0, slash), null, o.lastModified());
    }

    /**
     * ETag and size: the ETag changes with the content (for multipart uploads it is not an MD5, but
     * it still changes). Without an ETag, the size and modification time.
     */
    static String token(ObjectInfo o) {
        String eTag = o.eTag() == null ? "" : o.eTag().replace("\"", "");
        return eTag.isEmpty()
                ? o.size() + "-" + (o.lastModified() == null ? 0 : o.lastModified().toEpochMilli())
                : eTag + "-" + o.size();
    }

    private static boolean skipped(String relative) {
        for (String segment : relative.split("/")) {
            if (segment.startsWith(".")) {
                return true;
            }
        }
        return relative.substring(relative.lastIndexOf('/') + 1).startsWith("~$");
    }
}
