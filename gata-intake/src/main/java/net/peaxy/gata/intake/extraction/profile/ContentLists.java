package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.mineru.content.ContentListReader;
import net.peaxy.gata.intake.mineru.content.StructuredContentReader;
import net.peaxy.gata.intake.mineru.content.TextReplacements;
import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads a run's content list from the object store, whichever step wrote it. Every step after
 * parsing (300 images, 310 and 320 tables, 400 chunks) reads it here, so they all number the blocks
 * the same way and see the same text.
 *
 * <ul>
 * <li>Step 200 stores MinerU's output under the run's {@code mineru/} prefix. MinerU 4 returns
 *     {@code structured_content.json}, read by {@link StructuredContentReader}. A run parsed by
 *     MinerU 3 has {@code <name>_content_list_v2.json} there instead, read by
 *     {@link ContentListReader}, so runs from before the upgrade still load.</li>
 * <li>Step 210 writes a Markdown, text, CSV, or spreadsheet file's list under {@code text/} in the
 *     {@code content_list_v2.json} format.</li>
 * <li>Step 205 ({@code reread_text}) may store {@code textlayer/replacements.json}: texts read again
 *     from the PDF's text layer for some blocks. {@link #load} applies them; {@link #loadOriginal}
 *     does not, for step 205 itself and for comparing with MinerU's own text.</li>
 * </ul>
 *
 * <p>The folder decides the {@link ContentList.Origin}. A document type's step list has step 200
 * or step 210, never both, so a run has at most one of them. {@code mineru/} is listed first, so
 * loading a MinerU run costs one listing, and one more request to look for replacements.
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
     * The run's content list with step 205's replacements applied, or empty if neither step 200 nor
     * step 210 output is stored for the run.
     *
     * @throws ContentListException  the file is not a content list, or the replacements file is unreadable
     * @throws UncheckedIOException  the object store could not be read
     */
    public Optional<ContentList> load(String runPrefix) {
        return loadOriginal(runPrefix).map(list -> list.authored() ? list : replacements(runPrefix)
                .map(r -> r.applyTo(list))
                .orElse(list));
    }

    /** The run's content list as the parsing step stored it, without step 205's replacements. */
    public Optional<ContentList> loadOriginal(String runPrefix) {
        return find(ObjectKeys.mineruPrefix(runPrefix)).map(f -> read(f, ContentList.Origin.MINERU))
                .or(() -> find(ObjectKeys.textPrefix(runPrefix)).map(f -> read(f, ContentList.Origin.AUTHORED)));
    }

    /**
     * Step 205's replacements, if it stored any. A file that cannot be read stops the load rather
     * than being skipped: steps would otherwise chunk MinerU's text in one attempt and the
     * replacement in the next.
     */
    Optional<TextReplacements> replacements(String runPrefix) {
        String key = TextReplacements.key(runPrefix);
        if (store.head(key).isEmpty()) {
            return Optional.empty();
        }
        try (InputStream in = store.open(key)) {
            TextReplacements r = json.readValue(in, TextReplacements.class);
            if (r.version() != TextReplacements.VERSION) {
                throw new ContentListException("Unknown version " + r.version() + " of " + key
                        + "; refresh the run from step 205 (reread_text) to write it again");
            }
            return Optional.of(r);
        } catch (JacksonException e) {
            throw new ContentListException("Cannot read " + key + ": " + e.getOriginalMessage());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + key, e);
        }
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
