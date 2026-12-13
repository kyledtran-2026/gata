package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.llm.JsonSchema;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * What the chat model says about one table. This is the JSON shape the model must return.
 *
 * <p>The fields are kept apart because each has its own use: {@code kind} lets retrieval filter by
 * table type ("which parts lists mention 7A20520"), {@code purpose} and {@code summary} make the
 * table's own chunk findable by questions that never quote a cell, {@code columns} explains terse
 * headings ("IND", "UOC") to the chat model that later answers from the rows, and {@code keyTerms}
 * goes to full-text search.
 *
 * <p><b>Limits.</b> Every string has a maxLength and every list a maxItems. llama.cpp and vLLM
 * turn the schema into a grammar, so the limits hold while the model generates: a model caught in
 * a repetition loop (Gemma 4 does this under constrained decoding, even on small tables) ends the
 * field at its limit instead of writing until max-tokens. Each limit stays below 2000, the largest
 * repetition count llama.cpp's grammar accepts. The worst case of all fields together is about
 * 10,000 characters. Codes and part numbers take one token per two or three characters, so that is
 * up to about 5,000 tokens, within gata.extraction.table.max-tokens (6,144). A table with more than
 * {@value #MAX_COLUMNS} columns has its first {@value #MAX_COLUMNS} explained.
 *
 * @param kind     closest table type
 * @param title    short label, at most about 12 words
 * @param purpose  one sentence on what the table is for
 * @param summary  two to four sentences on what it lists and its scope
 * @param columns  what each column means, in column order
 * @param keyTerms equipment, systems, and codes the table is about
 */
public record TableDescription(Kind kind, String title, String purpose, String summary, List<ColumnNote> columns,
                               List<String> keyTerms) {

    static final int MAX_TITLE = 100;
    static final int MAX_PURPOSE = 300;
    static final int MAX_SUMMARY = 1000;
    static final int MAX_COLUMNS = 30;
    static final int MAX_COLUMN_NAME = 80;
    static final int MAX_MEANING = 160;
    static final int MAX_KEY_TERMS = 15;
    static final int MAX_KEY_TERM = 60;

    public enum Kind {
        PARTS_LIST,
        SPECIFICATION,
        SETTINGS_OR_LIMITS,
        CONTROLS_AND_INDICATORS,
        TROUBLESHOOTING,
        PROCEDURE,
        REFERENCE_LIST,
        CROSS_REFERENCE,
        REVISION_RECORD,
        FORM,
        OTHER
    }

    /**
     * @param column  column name as printed
     * @param meaning what its values are
     */
    public record ColumnNote(String column, String meaning) {

        public ColumnNote {
            column = column == null ? "" : column.strip();
            meaning = meaning == null ? "" : meaning.strip();
        }
    }

    /**
     * Tidies what the model returned. The schema guarantees the fields exist, but a model can still
     * send blank strings or blank list entries, and nothing downstream should have to check for that.
     */
    public TableDescription {
        kind = kind == null ? Kind.OTHER : kind;
        title = title == null ? "" : title.strip();
        purpose = purpose == null ? "" : purpose.strip();
        summary = summary == null ? "" : summary.strip();
        columns = columns == null ? List.of()
                : columns.stream().filter(c -> c != null && !c.column().isEmpty() && !c.meaning().isEmpty()).toList();
        keyTerms = keyTerms == null ? List.of()
                : keyTerms.stream().filter(t -> t != null && !t.isBlank()).map(String::strip).distinct().toList();
    }

    /**
     * The JSON schema sent as {@code response_format}. Strict mode needs every property listed in
     * {@code required} and {@code additionalProperties: false}.
     */
    static final JsonSchema SCHEMA = new JsonSchema("table_description", Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("kind", "title", "purpose", "summary", "columns", "keyTerms"),
            "properties", Map.of(
                    "kind", Map.of("type", "string", "enum", Arrays.stream(Kind.values()).map(Enum::name).toList()),
                    "title", Map.of("type", "string", "maxLength", MAX_TITLE),
                    "purpose", Map.of("type", "string", "maxLength", MAX_PURPOSE),
                    "summary", Map.of("type", "string", "maxLength", MAX_SUMMARY),
                    "columns", Map.of("type", "array", "maxItems", MAX_COLUMNS, "items", Map.of(
                            "type", "object",
                            "additionalProperties", false,
                            "required", List.of("column", "meaning"),
                            "properties", Map.of(
                                    "column", Map.of("type", "string", "maxLength", MAX_COLUMN_NAME),
                                    "meaning", Map.of("type", "string", "maxLength", MAX_MEANING)))),
                    "keyTerms", Map.of("type", "array", "maxItems", MAX_KEY_TERMS,
                            "items", Map.of("type", "string", "maxLength", MAX_KEY_TERM)))));
}
