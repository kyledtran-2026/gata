package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.ChunkSources.StoredImage;
import net.peaxy.gata.intake.chunking.ChunkSources.StoredTable;
import net.peaxy.gata.intake.chunking.ChunkSources.UploadedImage;
import net.peaxy.gata.intake.extraction.table.NormalizedTable;
import net.peaxy.gata.intake.extraction.table.TableCategory;
import net.peaxy.gata.intake.extraction.table.TableDescription;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads what step 400 builds chunks from: the run's tables and rows (gata_tables, gata_table_rows)
 * and image descriptions (gata_images). Three queries per run, whatever the number of tables; one
 * for an uploaded image.
 */
@Repository
public class ChunkSourceRepository {

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };
    private static final TypeReference<List<List<String>>> GRID = new TypeReference<>() {
    };
    private static final TypeReference<List<TableDescription.ColumnNote>> NOTES = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ChunkSourceRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public ChunkSources load(UUID runId) {
        Map<UUID, List<NormalizedTable.Row>> rows = rows(runId);
        Map<Integer, StoredTable> tables = new HashMap<>();
        jdbc.sql("""
                        SELECT id, element_index, element_indexes, category, label, caption, section_path,
                               first_page_idx, last_page_idx, page_labels, figure_element_index,
                               columns::text AS columns, header_rows::text AS header_rows, titles::text AS titles,
                               issues @> '[{"type": "CollapsedHeader"}]'::jsonb AS header_collapsed,
                               description_status, skip_reason, kind, title, purpose, summary,
                               column_notes::text AS column_notes, key_terms::text AS key_terms
                        FROM gata_tables
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query(rs -> {
                    UUID id = rs.getObject("id", UUID.class);
                    StoredTable t = new StoredTable(id, rs.getInt("element_index"),
                            integers(rs.getArray("element_indexes")), TableCategory.valueOf(rs.getString("category")),
                            rs.getString("label"), rs.getString("caption"), rs.getString("section_path"),
                            rs.getInt("first_page_idx"), rs.getInt("last_page_idx"), strings(rs.getArray("page_labels")),
                            (Integer) rs.getObject("figure_element_index"), read(rs.getString("columns"), STRINGS),
                            read(rs.getString("header_rows"), GRID), read(rs.getString("titles"), STRINGS),
                            rows.getOrDefault(id, List.of()), rs.getBoolean("header_collapsed"),
                            rs.getString("skip_reason"), description(rs));
                    tables.put(t.elementIndex(), t);
                });
        return new ChunkSources(tables, images(runId));
    }

    /**
     * Step 300's row for an uploaded image, element {@value Chunker#UPLOADED_IMAGE_ELEMENT}, whatever
     * its status. Empty when step 300 wrote none, as for a step list without step 300.
     */
    public Optional<UploadedImage> uploadedImage(UUID runId) {
        return jdbc.sql("""
                        SELECT element_index, status, skip_reason, coalesce(decorative, false) AS decorative,
                               title, description, visible_text, labels::text AS labels
                        FROM gata_images
                        WHERE ingestion_run_id = :runId AND element_index = :element
                        """)
                .param("runId", runId)
                .param("element", Chunker.UPLOADED_IMAGE_ELEMENT)
                .query((rs, rowNum) -> {
                    String status = rs.getString("status");
                    StoredImage described = "DESCRIBED".equals(status) ? storedImage(rs) : null;
                    return new UploadedImage(status, rs.getString("skip_reason"), described);
                })
                .optional();
    }

    private Map<UUID, List<NormalizedTable.Row>> rows(UUID runId) {
        Map<UUID, List<NormalizedTable.Row>> rows = new HashMap<>();
        jdbc.sql("""
                        SELECT r.table_id, r.row_no, r.page_idx, r.cells::text AS cells
                        FROM gata_table_rows r
                        JOIN gata_tables t ON t.id = r.table_id
                        WHERE t.ingestion_run_id = :runId
                        ORDER BY r.table_id, r.row_no
                        """)
                .param("runId", runId)
                .query(rs -> {
                    rows.computeIfAbsent(rs.getObject("table_id", UUID.class), k -> new ArrayList<>())
                            .add(new NormalizedTable.Row(rs.getInt("row_no"), read(rs.getString("cells"), STRINGS),
                                    (Integer) rs.getObject("page_idx")));
                });
        return rows;
    }

    /** Described images only: a skipped or failed image has nothing to add to a chunk. */
    private Map<Integer, StoredImage> images(UUID runId) {
        Map<Integer, StoredImage> images = new HashMap<>();
        jdbc.sql("""
                        SELECT element_index, coalesce(decorative, false) AS decorative, title, description,
                               visible_text, labels::text AS labels
                        FROM gata_images
                        WHERE ingestion_run_id = :runId AND status = 'DESCRIBED'
                        """)
                .param("runId", runId)
                .query(rs -> {
                    images.put(rs.getInt("element_index"), storedImage(rs));
                });
        return images;
    }

    private StoredImage storedImage(ResultSet rs) throws SQLException {
        return new StoredImage(rs.getInt("element_index"), rs.getBoolean("decorative"), rs.getString("title"),
                rs.getString("description"), rs.getString("visible_text"), read(rs.getString("labels"), STRINGS));
    }

    private @Nullable TableDescription description(ResultSet rs) throws SQLException {
        if (!"DESCRIBED".equals(rs.getString("description_status"))) {
            return null;
        }
        TableDescription.Kind kind;
        try {
            kind = TableDescription.Kind.valueOf(rs.getString("kind"));
        } catch (IllegalArgumentException | NullPointerException e) {
            kind = TableDescription.Kind.OTHER;
        }
        return new TableDescription(kind, rs.getString("title"), rs.getString("purpose"), rs.getString("summary"),
                read(rs.getString("column_notes"), NOTES), read(rs.getString("key_terms"), STRINGS));
    }

    private <T> T read(@Nullable String text, TypeReference<T> type) {
        return json.readValue(text == null || text.isBlank() ? "[]" : text, type);
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }

    private static List<Integer> integers(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((Integer[]) array.getArray());
    }
}
