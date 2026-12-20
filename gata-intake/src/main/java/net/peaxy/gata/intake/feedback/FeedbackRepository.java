package net.peaxy.gata.intake.feedback;

import net.peaxy.gata.core.release.ReleaseJson;
import net.peaxy.gata.core.release.ReleaseManifest.FeedbackScale;
import net.peaxy.gata.core.release.feedback.FeedbackManifest;
import net.peaxy.gata.core.release.feedback.FeedbackRecord;
import net.peaxy.gata.core.release.feedback.FeedbackValidator.KnownRelease;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** gata_feedback_imports and gata_feedback, and what feedback validation needs of gata_releases. */
@Repository
public class FeedbackRepository {

    private final JdbcClient jdbc;

    public FeedbackRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A release this GATA-IN built (BUILT, PUBLISHED or RETIRED): feedback can only be about one of those. */
    public Optional<KnownRelease> release(UUID releaseId) {
        return jdbc.sql("""
                        SELECT project_id, space_fingerprint,
                               (manifest -> 'feedback' ->> 'ratingMin')::int AS rating_min,
                               (manifest -> 'feedback' ->> 'ratingMax')::int AS rating_max
                        FROM gata_releases
                        WHERE id = :id AND status IN ('BUILT', 'PUBLISHED', 'RETIRED')
                        """)
                .param("id", releaseId)
                .query((rs, n) -> new KnownRelease(rs.getObject("project_id", UUID.class), rs.getString("space_fingerprint"),
                        new FeedbackScale(rs.getInt("rating_min"), rs.getInt("rating_max"))))
                .optional();
    }

    /** Records the bundle; false when it was imported before, in which case nothing else is written. */
    public boolean insertImport(FeedbackManifest m, FeedbackImportService.Arrival arrivedVia, @Nullable UUID syncKeyId,
                                @Nullable String signedKeyId) {
        return jdbc.sql("""
                        INSERT INTO gata_feedback_imports (bundle_id, project_id, application, build_version, install_id,
                            arrived_via, sync_key_id, signed_key_id, bundle_created, records, new_records)
                        VALUES (:bundle, :project, :app, :build, :install, :via, :key, :signed, :created, :records, 0)
                        ON CONFLICT (bundle_id) DO NOTHING
                        """)
                .param("bundle", m.bundleId()).param("project", m.projectId()).param("app", m.producer().application())
                .param("build", m.producer().build()).param("install", m.producer().installId()).param("via", arrivedVia.code())
                .param("key", syncKeyId).param("signed", signedKeyId)
                .param("created", Timestamp.from(m.createdAt())).param("records", m.records())
                .update() == 1;
    }

    /** Stores a record unless its feedbackId is already stored; returns whether it was new. */
    public boolean insertRecord(UUID bundleId, UUID projectId, FeedbackRecord r) {
        return jdbc.sql("""
                        INSERT INTO gata_feedback (feedback_id, bundle_id, release_id, project_id, space_fingerprint,
                            query_hash, asked_at, rated_at, query, search, answer, answer_model, rating, comment, user_ref,
                            results)
                        VALUES (:id, :bundle, :release, :project, :space, :queryHash, :asked, :rated, :query,
                            CAST(:search AS jsonb), :answer, :model, :rating, :comment, :userRef, CAST(:results AS jsonb))
                        ON CONFLICT (feedback_id) DO NOTHING
                        """)
                .param("id", r.feedbackId()).param("bundle", bundleId).param("release", r.releaseId())
                .param("project", projectId).param("space", r.spaceFingerprint()).param("queryHash", r.queryHash())
                .param("asked", Timestamp.from(r.askedAt()))
                .param("rated", r.ratedAt() == null ? null : Timestamp.from(r.ratedAt()))
                .param("query", r.query()).param("search", ReleaseJson.write(r.search()))
                .param("answer", r.answer()).param("model", r.answerModel()).param("rating", r.rating())
                .param("comment", r.comment()).param("userRef", r.userRef())
                .param("results", ReleaseJson.mapper().writeValueAsString(r.results()))
                .update() == 1;
    }

    public void setNewRecords(UUID bundleId, int newRecords) {
        jdbc.sql("UPDATE gata_feedback_imports SET new_records = :n WHERE bundle_id = :bundle")
                .param("bundle", bundleId).param("n", newRecords).update();
    }

    /** What the release's users thought of it. */
    public record Summary(UUID releaseId, long records, long rated, @Nullable Double meanRating,
                          Map<Integer, Long> ratings, List<NotRelevant> notRelevant) {
    }

    /** A passage users marked not relevant, by its stable key, with how often. */
    public record NotRelevant(UUID documentId, int documentVersion, int ordinal, long times) {
    }

    public Summary summary(UUID releaseId) {
        record Totals(long records, long rated, @Nullable Double mean) {
        }
        Totals totals = jdbc.sql("""
                        SELECT count(*) AS records, count(rated_at) AS rated, avg(rating)::float8 AS mean
                        FROM gata_feedback WHERE release_id = :id
                        """)
                .param("id", releaseId)
                .query((rs, n) -> new Totals(rs.getLong("records"), rs.getLong("rated"), rs.getObject("mean", Double.class)))
                .single();
        Map<Integer, Long> ratings = new LinkedHashMap<>();
        jdbc.sql("SELECT rating, count(*) AS n FROM gata_feedback WHERE release_id = :id AND rating IS NOT NULL GROUP BY rating ORDER BY rating")
                .param("id", releaseId)
                .query((rs, n) -> Map.entry(rs.getInt("rating"), rs.getLong("n")))
                .list().forEach(e -> ratings.put(e.getKey(), e.getValue()));
        List<NotRelevant> notRelevant = jdbc.sql("""
                        SELECT (r ->> 'documentId')::uuid AS document_id, (r ->> 'documentVersion')::int AS version,
                               (r ->> 'ordinal')::int AS ordinal, count(*) AS times
                        FROM gata_feedback f
                        CROSS JOIN LATERAL jsonb_array_elements(f.results) AS r
                        WHERE f.release_id = :id AND r ->> 'relevant' = 'false'
                        GROUP BY 1, 2, 3
                        ORDER BY times DESC, document_id, ordinal
                        LIMIT 20
                        """)
                .param("id", releaseId)
                .query((rs, n) -> new NotRelevant(rs.getObject("document_id", UUID.class), rs.getInt("version"),
                        rs.getInt("ordinal"), rs.getLong("times")))
                .list();
        return new Summary(releaseId, totals.records(), totals.rated(), totals.mean(), ratings, notRelevant);
    }
}
