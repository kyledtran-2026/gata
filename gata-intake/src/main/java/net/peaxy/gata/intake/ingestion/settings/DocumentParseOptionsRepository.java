package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.mineru.MineruProperties.OcrMode;
import net.peaxy.gata.intake.mineru.MineruProperties.ParseOptions;
import net.peaxy.gata.intake.mineru.MineruProperties.Tier;
import net.peaxy.gata.intake.mineru.ParseOverride;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL for MinerU parse options: a document's override (gata_documents.parse_ocr_mode,
 * .parse_tier) and what a run was submitted with (gata_ingestion_runs, same columns).
 *
 * <p>Columns hold the enums' codes; they are written with {@code code()} and read with the enums'
 * own lookup, never with literals (claude/enums.md).
 */
@Repository
public class DocumentParseOptionsRepository {

    private final JdbcClient jdbc;

    public DocumentParseOptionsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The document's override; {@link ParseOverride#NONE} for a document without one or not found. */
    public ParseOverride override(UUID documentId) {
        return jdbc.sql("SELECT parse_ocr_mode, parse_tier FROM gata_documents WHERE id = :documentId")
                .param("documentId", documentId)
                .query((rs, n) -> new ParseOverride(ocrMode(rs, "parse_ocr_mode"), tier(rs, "parse_tier")))
                .optional()
                .orElse(ParseOverride.NONE);
    }

    /** Sets the override; {@link ParseOverride#NONE} removes it. */
    public void save(UUID documentId, ParseOverride override) {
        jdbc.sql("""
                        UPDATE gata_documents
                        SET parse_ocr_mode = :ocrMode, parse_tier = :tier
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .param("ocrMode", override.ocrMode() == null ? null : override.ocrMode().code())
                .param("tier", override.tier() == null ? null : override.tier().code())
                .update();
    }

    /**
     * Records on the run the options its submission sends, guarded by the lease like every other
     * write of a running step. False when another worker owns the run now.
     */
    public boolean recordOnRun(UUID runId, String workerId, ParseOptions options) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET parse_ocr_mode = :ocrMode, parse_tier = :tier
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("ocrMode", options.ocrMode().code())
                .param("tier", options.tier() == null ? null : options.tier().code())
                .update() == 1;
    }

    /** What the run's last submission sent; empty when none was recorded. */
    public Optional<ParseOptions> recorded(UUID runId) {
        return jdbc.sql("SELECT parse_ocr_mode, parse_tier FROM gata_ingestion_runs WHERE id = :runId")
                .param("runId", runId)
                // A row mapper must not return null, so the row is read whole and the absent mode handled after.
                .query((rs, n) -> new ParseOverride(ocrMode(rs, "parse_ocr_mode"), tier(rs, "parse_tier")))
                .optional()
                .filter(row -> row.ocrMode() != null)
                .map(row -> new ParseOptions(row.tier(), row.ocrMode()));
    }

    private static @Nullable OcrMode ocrMode(ResultSet rs, String column) throws SQLException {
        String code = rs.getString(column);
        return code == null ? null : OcrMode.parse(code);
    }

    private static @Nullable Tier tier(ResultSet rs, String column) throws SQLException {
        String code = rs.getString(column);
        return code == null ? null : Tier.parse(code);
    }
}
