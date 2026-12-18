package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListReader;
import net.peaxy.gata.intake.mineru.content.StructuredContentReader;
import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads a run's content list from the object store, whichever step wrote it. Every step after
 * parsing (25 images, 26 and 27 tables, 30 chunks) reads it here, so they all number the blocks
 * the same way.
 *
 * <ul>
 * <li>Step 200 stores MinerU's output under the run's {@code mineru/} prefix. MinerU 4 returns
 *     {@code structured_content.json}, read by {@link StructuredContentReader}. A run parsed by
 *     MinerU 3 has {@code <name>_content_list_v2.json} there instead, read by
 *     {@link ContentListReader}, so runs from before the upgrade still load.</li>
 * <li>Step 210 writes a Markdown, text, CSV, or spreadsheet file's list under {@code text/} in the
 *     {@code content_list_v2.json} format.</li>
 * </ul>
 *
 * <p>The folder decides the {@link ContentList.Origin}. A document type's step list has step 200
 * or step 210, never both, so a run has at most one of them. {@code mineru/} is listed first, so
 * loading a MinerU run costs one listing.
 */
@Component
public class ContentLists {

    /** Name suffix of a {@code content_list_v2.json}; step 210 writes {@code <document object name>} + this. */
    public static final String SUFFIX = "_content_list_v2.json";

    private final ObjectStoreService store;
    private final JsonMapper json;

    public ContentLists(ObjectStoreService store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    /** Which file a content list is read from, and how. */
    private enum Format {
        STRUCTURED_CONTENT, CONTENT_LIST_V2
    }

    private record Found(String key, Format format) {
    }

    /**
     * The run's content list, or empty if neither step 200 nor step 210 output is stored for the run.
     *
     * @throws net.peaxy.gata.intake.mineru.content.ContentListException the file is not a content list
     * @throws UncheckedIOException                                 the object store could not be read
     */
    public Optional<ContentList> load(String runPrefix) {
        return find(ObjectKeys.mineruPrefix(runPrefix)).map(f -> read(f, ContentList.Origin.MINERU))
                .or(() -> find(ObjectKeys.textPrefix(runPrefix)).map(f -> read(f, ContentList.Origin.AUTHORED)));
    }

    /**
     * Structured Content first: a prefix holds one or the other, and MinerU 4's file is the one to
     * use if an archive ever had both.
     */
    private Optional<Found> find(String prefix) {
        List<String> keys;
        try (Stream<ObjectInfo> objects = store.list(prefix)) {
            keys = objects.map(ObjectInfo::key).toList();
        }
        return keys.stream().filter(k -> k.equals(prefix + StructuredContentReader.FILE_NAME)).findFirst()
                .map(k -> new Found(k, Format.STRUCTURED_CONTENT))
                .or(() -> keys.stream().filter(k -> k.endsWith(SUFFIX)).findFirst()
                        .map(k -> new Found(k, Format.CONTENT_LIST_V2)));
    }

    private ContentList read(Found found, ContentList.Origin origin) {
        try (InputStream in = store.open(found.key())) {
            return switch (found.format()) {
                case STRUCTURED_CONTENT -> StructuredContentReader.read(in, json);
                case CONTENT_LIST_V2 -> ContentListReader.read(in, json, origin);
            };
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + found.key(), e);
        }
    }
}
