package net.peaxy.gata.intake.llm.failure;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * The item a model call was for, as a failure record names it: a key that finds it again, a label
 * people recognize in the document, and the columns that join it to its table.
 *
 * @param key           stable within the run across attempts and refreshes (see the factories)
 * @param label         for example {@code chunk 42 "3.2 Hydraulic reservoir" ("Remove the four…")}
 * @param chunkId       set for CHUNK items
 * @param elementIndex  content-list element, for IMAGE, TABLE and TABLE_PAGE items
 * @param pageIdx       0-based page, when the item has one
 */
public record ItemRef(Type type, String key, String label, @Nullable UUID chunkId, @Nullable Integer elementIndex,
                      @Nullable Integer pageIdx) {

    /** The key of the one DOCUMENT item a run has. */
    public static final String DOCUMENT_KEY = "document";

    /** What kind of item; the value stored in gata_llm_failures.item_type. */
    @Catalogued(name = "failureItemType", description = "What a failed model call was working on.",
            columns = "gata_llm_failures.item_type")
    public enum Type implements CodedValue {

        CHUNK("Chunk", "A chunk: its context line (step 500) or its questions (step 600)."),
        IMAGE("Image", "An image described by step 300."),
        TABLE("Table", "A table described by step 320."),
        TABLE_PAGE("Table page", "One page of a table read again from its page image by step 310."),
        DOCUMENT("Document", "The whole document: what it covers (step 650).");

        private final String label;
        private final String description;

        Type(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    public ItemRef {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(label, "label");
        if ((type == Type.CHUNK) != (chunkId != null)) {
            throw new IllegalArgumentException("A chunk id is required for CHUNK items and only for them");
        }
    }

    /** A chunk, keyed by its id: chunks are recreated only by a refresh from chunking, which deletes their rows. */
    public static ItemRef chunk(UUID chunkId, String label) {
        return new ItemRef(Type.CHUNK, chunkId.toString(), label, chunkId, null, null);
    }

    /** The run's document as a whole. */
    public static ItemRef document(String label) {
        return new ItemRef(Type.DOCUMENT, DOCUMENT_KEY, label, null, null, null);
    }

    /** An image, keyed by its content-list element: the element index is stable while the content list is. */
    public static ItemRef image(int elementIndex, @Nullable Integer pageIdx, String label) {
        return new ItemRef(Type.IMAGE, elementKey(elementIndex), label, null, elementIndex, pageIdx);
    }

    /** A table, keyed by its first content-list element, as gata_tables.element_index is. */
    public static ItemRef table(int elementIndex, @Nullable Integer pageIdx, String label) {
        return new ItemRef(Type.TABLE, elementKey(elementIndex), label, null, elementIndex, pageIdx);
    }

    /** The key of an IMAGE, TABLE or TABLE_PAGE item, for clearing by element without building the whole reference. */
    public static String elementKey(int elementIndex) {
        return "element:" + elementIndex;
    }

    /**
     * One page of a table read again from its page image (step 310), keyed by the page's own
     * content-list element, as gata_table_extractions keys it: step 310 runs before step 320 gives
     * the table an id.
     */
    public static ItemRef tablePage(int elementIndex, int pageIdx, String label) {
        return new ItemRef(Type.TABLE_PAGE, elementKey(elementIndex), label, null, elementIndex, pageIdx);
    }
}
