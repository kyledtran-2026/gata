package net.peaxy.gata.intake.questions.settings;

import net.peaxy.gata.intake.chunking.ChunkKind;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.SQLException;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** SQL for gata_project_question_settings: the project layer of the question settings. */
@Repository
public class ProjectQuestionSettingsRepository {

    private static final TypeReference<Map<ChunkKind, Integer>> PER_KIND = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ProjectQuestionSettingsRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The project's settings; {@link QuestionOverrides#NONE} when it has no row. */
    public QuestionOverrides find(UUID projectId) {
        return jdbc.sql("""
                        SELECT per_chunk, per_kind::text AS per_kind, kinds, min_tokens
                        FROM gata_project_question_settings
                        WHERE project_id = :projectId
                        """)
                .param("projectId", projectId)
                .query((rs, n) -> new QuestionOverrides(rs.getObject("per_chunk", Integer.class),
                        json.readValue(rs.getString("per_kind"), PER_KIND), kinds(rs.getArray("kinds")),
                        rs.getObject("min_tokens", Integer.class)))
                .optional()
                .orElse(QuestionOverrides.NONE);
    }

    /** Replaces the project's settings; settings that set nothing delete the row, so the project has none. */
    public void save(UUID projectId, QuestionOverrides settings) {
        if (settings.setsNothing()) {
            jdbc.sql("DELETE FROM gata_project_question_settings WHERE project_id = :projectId")
                    .param("projectId", projectId)
                    .update();
            return;
        }
        jdbc.sql("""
                        INSERT INTO gata_project_question_settings (project_id, per_chunk, per_kind, kinds, min_tokens)
                        VALUES (:projectId, :perChunk, CAST(:perKind AS jsonb), CAST(:kinds AS text[]), :minTokens)
                        ON CONFLICT (project_id) DO UPDATE
                            SET per_chunk  = EXCLUDED.per_chunk,
                                per_kind   = EXCLUDED.per_kind,
                                kinds      = EXCLUDED.kinds,
                                min_tokens = EXCLUDED.min_tokens
                        """)
                .param("projectId", projectId)
                .param("perChunk", settings.perChunk())
                .param("perKind", json.writeValueAsString(settings.perKind()))
                .param("kinds", settings.kinds() == null ? null
                        : settings.kinds().stream().map(Enum::name).sorted().collect(Collectors.joining(",", "{", "}")))
                .param("minTokens", settings.minTokens())
                .update();
    }

    private static @Nullable Set<ChunkKind> kinds(@Nullable Array array) throws SQLException {
        if (array == null) {
            return null;
        }
        Set<ChunkKind> out = EnumSet.noneOf(ChunkKind.class);
        for (String s : (String[]) array.getArray()) {
            out.add(ChunkKind.valueOf(s));
        }
        return out;
    }
}
