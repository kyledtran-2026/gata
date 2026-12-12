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
 * Reads a run's {@code content_list_v2.json} from the object store, whichever step wrote it.
 *
 * <ul>
 * <li>Step 20 stores MinerU's output under the run's {@code mineru/} prefix. MinerU names the file
 *     after the submitted document ({@code <name>_content_list_v2.json}).</li>
 * <li>Step 21 writes a Markdown, text, CSV, or spreadsheet file's list under {@code text/}, with
 *     the same name and format.</li>
 * </ul>
 *
 * <p>The folder decides the {@link ContentList.Origin}, so the file itself stays exactly MinerU's
 * format. A document type's step list has step 20 or step 21, never both, so a run has at most one
 * of the two. {@code mineru/} is listed first, so loading a MinerU run costs one listing, as it
 * always has.
 *
 * <p>The suffix excludes MinerU's older {@code _content_list.json}, which has a different shape.
 */
@Component
public class ContentLists {

    /** Name suffix of a content list; step 21 writes {@code <document object name>} + this. */
    public static final String SUFFIX = "_content_list_v2.json";

    private final ObjectStoreService store;
    private final JsonMapper json;

    public ContentLists(ObjectStoreService store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    /** The run's content list, or empty if neither step 20 nor step 21 output is stored for the run. */
    public Optional<ContentList> load(String runPrefix) {
        return find(ObjectKeys.mineruPrefix(runPrefix)).map(key -> read(key, ContentList.Origin.MINERU))
                .or(() -> find(ObjectKeys.textPrefix(runPrefix)).map(key -> read(key, ContentList.Origin.AUTHORED)));
    }

    private Optional<String> find(String prefix) {
        try (Stream<ObjectInfo> objects = store.list(prefix)) {
            return objects.map(ObjectInfo::key).filter(k -> k.endsWith(SUFFIX)).findFirst();
        }
    }

    private ContentList read(String key, ContentList.Origin origin) {
        try (InputStream in = store.open(key)) {
            return ContentListReader.read(in, json, origin);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + key, e);
        }
    }
}