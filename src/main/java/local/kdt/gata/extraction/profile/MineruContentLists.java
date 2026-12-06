package local.kdt.gata.extraction.profile;

import local.kdt.gata.mineru.content.ContentList;
import local.kdt.gata.mineru.content.ContentListReader;
import local.kdt.gata.objectstore.ObjectInfo;
import local.kdt.gata.objectstore.ObjectKeys;
import local.kdt.gata.objectstore.ObjectStoreService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads a run's {@code content_list_v2.json} from the object store.
 *
 * <p>MinerU names the file after the submitted document ({@code <name>_content_list_v2.json}), so
 * it is found by suffix under the run's {@code mineru/} prefix. The suffix excludes the older
 * {@code _content_list.json}, which has a different shape.
 */
@Component
public class MineruContentLists {

    static final String SUFFIX = "_content_list_v2.json";

    private final ObjectStoreService store;
    private final JsonMapper json;

    public MineruContentLists(ObjectStoreService store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    /** The run's content list, or empty if MinerU output for the run is not stored. */
    public Optional<ContentList> load(String runPrefix) {
        Optional<String> key;
        try (Stream<ObjectInfo> objects = store.list(ObjectKeys.mineruPrefix(runPrefix))) {
            key = objects.map(ObjectInfo::key).filter(k -> k.endsWith(SUFFIX)).findFirst();
        }
        if (key.isEmpty()) {
            return Optional.empty();
        }
        try (InputStream in = store.open(key.get())) {
            return Optional.of(ContentListReader.read(in, json));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + key.get(), e);
        }
    }
}
