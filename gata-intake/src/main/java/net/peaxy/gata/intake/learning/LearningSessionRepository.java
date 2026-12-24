package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.model.DocumentStatus;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * gata_learning_sessions, gata_learning_samples and gata_learning_proposals.
 *
 * <p>Statuses, roles, reasons and generators are bound by their codes and read back with
 * {@code valueOf}. The literals in the SQL below ({@code 'COLLECTING'}, {@code 'ANALYZING'},
 * {@code 'IMAGE'}, the open statuses) are the same codes written out, because they are part of the
 * statement text; the open statuses are those of {@link LearningStatus#open()}, and the partial
 * index {@code gata_learning_sessions_open_uk} names the same three.
 *
 * <p>The analysis job follows the worker's lease pattern (RunRepository, SourceRepository): a claim
 * with FOR UPDATE SKIP LOCKED, and every later write guarded by {@code locked_by = :workerId}, so an
 * instance that lost its lease cannot overwrite the new owner's results.
 *
 * <p>Step ids are bound from {@link Step}, never written as numbers.
 */
@Repository
public class LearningSessionRepository {

    /** A session the job claimed: what the analysis needs to start. */
    public record Claim(UUID sessionId, UUID projectId, ProposalMethod method, int analysisNo) {
    }

    /**
     * A sample as the analysis reads it.
     *
     * @param runPrefix the object-store prefix of the sample's run; null when the run is gone
     */
    public record AnalysisSample(UUID documentId, String filename, @Nullable String runPrefix, SampleState state,
                                 @Nullable SampleExclusion excludedReason, @Nullable Integer pinNo) {
    }

    /** A sample's current group and pin, for moving samples between groups. */
    public record Placement(UUID documentId, @Nullable Integer groupNo, @Nullable Integer pinNo) {
    }

    /**
     * A proposal as stored.
     *
     * @param evidence the evidence as JSON text
     */
    public record ProposalRow(UUID id, int analysisNo, int groupNo, ProposalGenerator generator, ProposalStatus status,
                              UUID baselineProfileId, double trainScore, @Nullable Double holdoutScore,
                              double baselineTrainScore, @Nullable Double baselineHoldoutScore,
                              @Nullable Double agreement, @Nullable Double baselineAgreement, List<ProposalFlag> flags,
                              String evidence, @Nullable String source, String generatorVersion, long durationMs,
                              @Nullable UUID acceptedProfileId, Instant created, @Nullable ModelUse model) {

        public ProposalRow {
            flags = List.copyOf(flags);
        }

        /** A proposal written without a model. */
        public ProposalRow(UUID id, int analysisNo, int groupNo, ProposalGenerator generator, ProposalStatus status,
                           UUID baselineProfileId, double trainScore, @Nullable Double holdoutScore,
                           double baselineTrainScore, @Nullable Double baselineHoldoutScore, @Nullable Double agreement,
                           @Nullable Double baselineAgreement, List<ProposalFlag> flags, String evidence,
                           @Nullable String source, String generatorVersion, long durationMs,
                           @Nullable UUID acceptedProfileId, Instant created) {
            this(id, analysisNo, groupNo, generator, status, baselineProfileId, trainScore, holdoutScore,
                    baselineTrainScore, baselineHoldoutScore, agreement, baselineAgreement, flags, evidence, source,
                    generatorVersion, durationMs, acceptedProfileId, created, null);
        }
    }

    /**
     * A proposal to write; the analysis fills it, the repository stores it.
     *
     * @param profile the generated profile; null on an EXISTING proposal, which proposes the baseline itself
     * @param model   the model the profile was written with; null unless the chat model wrote it
     */
    public record NewProposal(int groupNo, ProposalGenerator generator, UUID baselineProfileId, double trainScore,
                              @Nullable Double holdoutScore, double baselineTrainScore,
                              @Nullable Double baselineHoldoutScore, @Nullable Double agreement,
                              @Nullable Double baselineAgreement, Collection<ProposalFlag> flags, String evidence,
                              String generatorVersion, long durationMs, @Nullable ProposedProfile profile,
                              @Nullable ModelUse model) {

        /** A proposal written without a model. */
        public NewProposal(int groupNo, ProposalGenerator generator, UUID baselineProfileId, double trainScore,
                           @Nullable Double holdoutScore, double baselineTrainScore,
                           @Nullable Double baselineHoldoutScore, @Nullable Double agreement,
                           @Nullable Double baselineAgreement, Collection<ProposalFlag> flags, String evidence,
                           String generatorVersion, long durationMs, @Nullable ProposedProfile profile) {
            this(groupNo, generator, baselineProfileId, trainScore, holdoutScore, baselineTrainScore,
                    baselineHoldoutScore, agreement, baselineAgreement, flags, evidence, generatorVersion, durationMs,
                    profile, null);
        }
    }

    /**
     * A generated profile as it is saved if accepted, stored the way gata_extraction_profiles stores
     * a profile: the YAML a person reads, its tree as JSON, and the SHA-256 of the YAML.
     */
    public record ProposedProfile(String name, String source, String definition, String sha256) {
    }

    private static final String COLUMNS = """
            id, project_id, kind, status, method, error, created, updated, analyzed_at, closed_at""";

    private static final String OPEN = "('COLLECTING', 'ANALYZING', 'PROPOSED')";

    /**
     * A sample's state, from its exclusion and its run (aliases {@code s} and {@code r}): EXCLUDED
     * with a reason; FAILED when the run is gone or failed before parsing finished; PARSED once a
     * parsing step is done (the run waits at the hold point or has gone further); WAITING otherwise.
     * v_gata_learning_sessions counts by the same rule.
     */
    private static final String STATE = """
            CASE
                WHEN s.excluded_reason IS NOT NULL THEN 'EXCLUDED'
                WHEN r.id IS NULL THEN 'FAILED'
                WHEN r.current_step > greatest(:mineru, :authored)
                     OR (r.current_step IN (:mineru, :authored) AND r.step_status = 'DONE')
                    THEN 'PARSED'
                WHEN r.step_status = 'FAILED' THEN 'FAILED'
                ELSE 'WAITING'
            END""";

    private static final String PROPOSAL_COLUMNS = """
            id, analysis_no, group_no, generator, status, baseline_profile_id, train_score, holdout_score,
            baseline_train_score, baseline_holdout_score, agreement, baseline_agreement, flags, evidence::text AS evidence,
            source, generator_version, duration_ms, accepted_profile_id, created, model, prompt_version, prompt_tokens,
            output_tokens""";

    private static final RowMapper<LearningSession> SESSION = (rs, n) -> new LearningSession(
            rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
            LearningSessionKind.valueOf(rs.getString("kind")), LearningStatus.valueOf(rs.getString("status")),
            ProposalMethod.valueOf(rs.getString("method")), rs.getString("error"),
            required(rs, "created"), required(rs, "updated"), instant(rs.getTimestamp("analyzed_at")),
            instant(rs.getTimestamp("closed_at")));

    private static final RowMapper<ProposalRow> PROPOSAL = (rs, n) -> new ProposalRow(
            rs.getObject("id", UUID.class), rs.getInt("analysis_no"), rs.getInt("group_no"),
            ProposalGenerator.valueOf(rs.getString("generator")), ProposalStatus.valueOf(rs.getString("status")),
            rs.getObject("baseline_profile_id", UUID.class), rs.getDouble("train_score"),
            rs.getObject("holdout_score", Double.class), rs.getDouble("baseline_train_score"),
            rs.getObject("baseline_holdout_score", Double.class), rs.getObject("agreement", Double.class),
            rs.getObject("baseline_agreement", Double.class), flags(rs), rs.getString("evidence"),
            rs.getString("source"), rs.getString("generator_version"), rs.getLong("duration_ms"),
            rs.getObject("accepted_profile_id", UUID.class), required(rs, "created"),
            rs.getString("model") == null ? null : new ModelUse(rs.getString("model"), rs.getString("prompt_version"),
                    rs.getObject("prompt_tokens", Integer.class), rs.getObject("output_tokens", Integer.class)));

    private final JdbcClient jdbc;

    public LearningSessionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // -----------------------------------------------------------------------
    // Sessions
    // -----------------------------------------------------------------------

    /**
     * Opens a session in COLLECTING; empty when the project already has an open one. The partial
     * unique index decides, so two concurrent starts cannot both succeed.
     */
    public Optional<UUID> insertOpen(UUID projectId, LearningSessionKind kind, ProposalMethod method) {
        return jdbc.sql("""
                        INSERT INTO gata_learning_sessions (project_id, kind, status, method)
                        VALUES (:projectId, :kind, 'COLLECTING', :method)
                        ON CONFLICT (project_id) WHERE status IN %s DO NOTHING
                        RETURNING id
                        """.formatted(OPEN))
                .param("projectId", projectId).param("kind", kind.code()).param("method", method.code())
                .query(UUID.class)
                .optional();
    }

    public Optional<LearningSession> find(UUID sessionId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_learning_sessions WHERE id = :id")
                .param("id", sessionId).query(SESSION).optional();
    }

    /** Locks the session row, so two requests changing one session run one after the other. */
    public Optional<LearningSession> lock(UUID sessionId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_learning_sessions WHERE id = :id FOR UPDATE")
                .param("id", sessionId).query(SESSION).optional();
    }

    public Optional<LearningSession> findOpen(UUID projectId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_learning_sessions WHERE project_id = :projectId AND status IN "
                        + OPEN)
                .param("projectId", projectId).query(SESSION).optional();
    }

    /** The project's sessions, newest first. */
    public List<LearningSession> list(UUID projectId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_learning_sessions WHERE project_id = :projectId "
                        + "ORDER BY created DESC, id DESC")
                .param("projectId", projectId).query(SESSION).list();
    }

    /**
     * Moves a session from {@code from} to {@code to}; false when it was in another status. Closing
     * (APPLIED, CANCELLED) stamps {@code closed_at}, as the table's check requires. {@code error} is
     * written as given, so a successful step clears the last failure. A lease ends with the move: a
     * session cancelled while ANALYZING is no longer the job's, and the job's own writes, guarded by
     * the lease, then change nothing.
     */
    public boolean transition(UUID sessionId, LearningStatus from, LearningStatus to, @Nullable String error) {
        String closed = to.open() ? "" : ", closed_at = now()";
        return jdbc.sql("UPDATE gata_learning_sessions SET status = :to, error = :error, locked_by = NULL, "
                        + "lease_expires_at = NULL" + closed + " WHERE id = :id AND status = :from")
                .param("id", sessionId).param("from", from.code()).param("to", to.code()).param("error", error)
                .update() == 1;
    }

    /** The number of the session's last requested analysis; 0 before the first. */
    public int analysisNo(UUID sessionId) {
        return jdbc.sql("SELECT analysis_no FROM gata_learning_sessions WHERE id = :id")
                .param("id", sessionId).query(Integer.class).optional().orElse(0);
    }

    /** The report of the session's last finished analysis, as JSON text; empty before the first. */
    public Optional<String> report(UUID sessionId) {
        return jdbc.sql("SELECT report::text FROM gata_learning_sessions WHERE id = :id AND report IS NOT NULL")
                .param("id", sessionId).query(String.class).optional();
    }

    // -----------------------------------------------------------------------
    // The analysis job
    // -----------------------------------------------------------------------

    /**
     * Asks for an analysis: the session moves from {@code from} to ANALYZING with the method given,
     * and gets the next analysis number, which its proposals will carry. Empty when the session was
     * in another status.
     */
    public Optional<Integer> requestAnalysis(UUID sessionId, LearningStatus from, ProposalMethod method) {
        return jdbc.sql("""
                        UPDATE gata_learning_sessions
                        SET status = 'ANALYZING', method = :method, analysis_no = analysis_no + 1, error = NULL
                        WHERE id = :id AND status = :from
                        RETURNING analysis_no
                        """)
                .param("id", sessionId).param("from", from.code()).param("method", method.code())
                .query(Integer.class).optional();
    }

    /**
     * Claims the session that has waited longest in ANALYZING with no live lease: one never claimed,
     * or one whose instance stopped renewing. SKIP LOCKED keeps two instances off the same session.
     * A session of a disabled project waits in ANALYZING until the project is enabled.
     */
    public Optional<Claim> claim(String workerId, Duration lease) {
        return jdbc.sql("""
                        WITH candidate AS (
                            SELECT id
                            FROM gata_learning_sessions
                            WHERE status = 'ANALYZING'
                              AND (locked_by IS NULL OR lease_expires_at < now())
                              AND project_id IN (SELECT lp.project_id FROM v_gata_live_projects lp)
                            ORDER BY updated
                            LIMIT 1
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE gata_learning_sessions s
                        SET locked_by = :workerId, lease_expires_at = now() + make_interval(secs => :leaseSeconds)
                        FROM candidate c
                        WHERE s.id = c.id
                        RETURNING s.id, s.project_id, s.method, s.analysis_no
                        """)
                .param("workerId", workerId).param("leaseSeconds", lease.toSeconds())
                .query((rs, n) -> new Claim(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                        ProposalMethod.valueOf(rs.getString("method")), rs.getInt("analysis_no")))
                .optional();
    }

    /** Extends the lease; false means the session is no longer this instance's (cancelled, or taken over). */
    public boolean heartbeat(UUID sessionId, String workerId, Duration lease) {
        return jdbc.sql("""
                        UPDATE gata_learning_sessions
                        SET lease_expires_at = now() + make_interval(secs => :leaseSeconds)
                        WHERE id = :id AND locked_by = :workerId AND status = 'ANALYZING'
                        """)
                .param("id", sessionId).param("workerId", workerId).param("leaseSeconds", lease.toSeconds())
                .update() == 1;
    }

    /**
     * Locks the session for writing an analysis's results, if it is still this instance's and still
     * that analysis. False when it was cancelled, taken over, or analyzed again since.
     */
    public boolean lockOwned(UUID sessionId, String workerId, int analysisNo) {
        return jdbc.sql("""
                        SELECT id FROM gata_learning_sessions
                        WHERE id = :id AND status = 'ANALYZING' AND locked_by = :workerId AND analysis_no = :analysisNo
                        FOR UPDATE
                        """)
                .param("id", sessionId).param("workerId", workerId).param("analysisNo", analysisNo)
                .query(UUID.class).optional().isPresent();
    }

    /** Ends a successful analysis: PROPOSED with its report, the lease released. */
    public boolean finish(UUID sessionId, String workerId, String reportJson) {
        return jdbc.sql("""
                        UPDATE gata_learning_sessions
                        SET status = 'PROPOSED', report = CAST(:report AS jsonb), analyzed_at = now(), error = NULL,
                            locked_by = NULL, lease_expires_at = NULL
                        WHERE id = :id AND status = 'ANALYZING' AND locked_by = :workerId
                        """)
                .param("id", sessionId).param("workerId", workerId).param("report", reportJson)
                .update() == 1;
    }

    /**
     * Ends a failed analysis: back to COLLECTING with the error, the lease released. The report and
     * proposals of the analysis before it stay. False when the session is no longer this instance's.
     */
    public boolean fail(UUID sessionId, String workerId, String error) {
        return jdbc.sql("""
                        UPDATE gata_learning_sessions
                        SET status = 'COLLECTING', error = :error, locked_by = NULL, lease_expires_at = NULL
                        WHERE id = :id AND status = 'ANALYZING' AND locked_by = :workerId
                        """)
                .param("id", sessionId).param("workerId", workerId).param("error", error)
                .update() == 1;
    }

    // -----------------------------------------------------------------------
    // Samples
    // -----------------------------------------------------------------------

    /**
     * Makes a document a sample with its newest run. A document that already is one is pointed at
     * its newest run, and its group and role go, since its content may have changed; analysis sets
     * them again. A run without a parsing step (an image) is excluded as IMAGE at once, since it has
     * no headings to learn from.
     *
     * @param include whether a person's exclusion ends: true when a person adds the document, false
     *                when an upload does, so uploading a file again does not undo an exclusion
     */
    public void addSample(UUID sessionId, UUID documentId, boolean include) {
        jdbc.sql("""
                        INSERT INTO gata_learning_samples (session_id, document_id, run_id, excluded_reason)
                        SELECT :sessionId, :documentId, r.id,
                               CASE WHEN r.id IS NOT NULL AND NOT (:mineru = ANY (r.steps) OR :authored = ANY (r.steps))
                                    THEN 'IMAGE' END
                        FROM (SELECT 1) one
                        LEFT JOIN LATERAL (
                            SELECT r.id, r.steps
                            FROM gata_ingestion_runs r
                            JOIN gata_document_versions v ON v.id = r.version_id
                            WHERE v.document_id = :documentId
                            ORDER BY r.created DESC, r.id DESC
                            LIMIT 1
                        ) r ON true
                        ON CONFLICT (session_id, document_id) DO UPDATE
                        SET run_id = EXCLUDED.run_id,
                            excluded_reason = CASE
                                WHEN gata_learning_samples.excluded_reason = 'EXCLUDED_BY_USER' AND NOT :include
                                    THEN gata_learning_samples.excluded_reason
                                ELSE EXCLUDED.excluded_reason
                            END,
                            group_no = NULL,
                            role = NULL
                        """)
                .param("sessionId", sessionId).param("documentId", documentId).param("include", include)
                .param("mineru", Step.PARSE_MINERU.id()).param("authored", Step.PARSE_AUTHORED.id())
                .update();
    }

    /** The session's samples in the order they were added, each with its state ({@link #STATE}). */
    public List<LearningSample> samples(UUID sessionId) {
        return jdbc.sql("""
                        SELECT s.document_id, d.original_filename, s.run_id, s.role, s.group_no, s.excluded_reason,
                               s.pin_no, s.added, %s AS state
                        FROM gata_learning_samples s
                        JOIN gata_documents d ON d.id = s.document_id
                        LEFT JOIN gata_ingestion_runs r ON r.id = s.run_id
                        WHERE s.session_id = :sessionId
                        ORDER BY s.added, s.document_id
                        """.formatted(STATE))
                .param("sessionId", sessionId)
                .param("mineru", Step.PARSE_MINERU.id()).param("authored", Step.PARSE_AUTHORED.id())
                .query((rs, n) -> new LearningSample(rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getObject("run_id", UUID.class),
                        SampleState.valueOf(rs.getString("state")), coded(rs.getString("role"), SampleRole.class),
                        rs.getObject("group_no", Integer.class),
                        coded(rs.getString("excluded_reason"), SampleExclusion.class),
                        rs.getObject("pin_no", Integer.class), required(rs, "added")))
                .list();
    }

    /** The session's samples as the analysis reads them, in the order they were added. */
    public List<AnalysisSample> analysisSamples(UUID sessionId) {
        return jdbc.sql("""
                        SELECT s.document_id, d.original_filename, r.object_prefix, s.excluded_reason, s.pin_no,
                               %s AS state
                        FROM gata_learning_samples s
                        JOIN gata_documents d ON d.id = s.document_id
                        LEFT JOIN gata_ingestion_runs r ON r.id = s.run_id
                        WHERE s.session_id = :sessionId
                        ORDER BY s.added, s.document_id
                        """.formatted(STATE))
                .param("sessionId", sessionId)
                .param("mineru", Step.PARSE_MINERU.id()).param("authored", Step.PARSE_AUTHORED.id())
                .query((rs, n) -> new AnalysisSample(rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getString("object_prefix"),
                        SampleState.valueOf(rs.getString("state")),
                        coded(rs.getString("excluded_reason"), SampleExclusion.class),
                        rs.getObject("pin_no", Integer.class)))
                .list();
    }

    /**
     * Leaves a sample out of analysis, keeping it in the record. Its group and role go, as the
     * table's check requires. False when the document is not a sample of the session.
     */
    public boolean exclude(UUID sessionId, UUID documentId, SampleExclusion reason) {
        return jdbc.sql("""
                        UPDATE gata_learning_samples
                        SET excluded_reason = :reason, group_no = NULL, role = NULL
                        WHERE session_id = :sessionId AND document_id = :documentId
                        """)
                .param("sessionId", sessionId).param("documentId", documentId).param("reason", reason.code())
                .update() == 1;
    }

    /**
     * Clears what the last analysis decided, before a new analysis writes its own: every group and
     * role, and the exclusions analysis makes (NO_STRUCTURE, PARSE_FAILED). A person's exclusions
     * and IMAGE stay.
     */
    public void clearAnalysis(UUID sessionId) {
        jdbc.sql("""
                        UPDATE gata_learning_samples
                        SET group_no = NULL, role = NULL,
                            excluded_reason = CASE WHEN excluded_reason IN ('NO_STRUCTURE', 'PARSE_FAILED') THEN NULL
                                                   ELSE excluded_reason END
                        WHERE session_id = :sessionId
                        """)
                .param("sessionId", sessionId).update();
    }

    /** Puts a sample in a group with a role, unless it was excluded meanwhile. */
    public void place(UUID sessionId, UUID documentId, int groupNo, SampleRole role) {
        jdbc.sql("""
                        UPDATE gata_learning_samples SET group_no = :groupNo, role = :role
                        WHERE session_id = :sessionId AND document_id = :documentId AND excluded_reason IS NULL
                        """)
                .param("sessionId", sessionId).param("documentId", documentId).param("groupNo", groupNo)
                .param("role", role.code()).update();
    }

    /** Excludes a sample for a reason analysis found, unless it was excluded meanwhile. */
    public void excludeByAnalysis(UUID sessionId, UUID documentId, SampleExclusion reason) {
        jdbc.sql("""
                        UPDATE gata_learning_samples SET excluded_reason = :reason, group_no = NULL, role = NULL
                        WHERE session_id = :sessionId AND document_id = :documentId AND excluded_reason IS NULL
                        """)
                .param("sessionId", sessionId).param("documentId", documentId).param("reason", reason.code()).update();
    }

    /** Every sample's group from the last analysis and its pin. */
    public List<Placement> placements(UUID sessionId) {
        return jdbc.sql("""
                        SELECT document_id, group_no, pin_no FROM gata_learning_samples
                        WHERE session_id = :sessionId ORDER BY added, document_id
                        """)
                .param("sessionId", sessionId)
                .query((rs, n) -> new Placement(rs.getObject("document_id", UUID.class),
                        rs.getObject("group_no", Integer.class), rs.getObject("pin_no", Integer.class)))
                .list();
    }

    /** Sets or, with null, removes the pin of the given samples. */
    public void pin(UUID sessionId, Collection<UUID> documentIds, @Nullable Integer pinNo) {
        if (documentIds.isEmpty()) {
            return;
        }
        jdbc.sql("""
                        UPDATE gata_learning_samples SET pin_no = :pinNo
                        WHERE session_id = :sessionId AND document_id = ANY (CAST(:ids AS uuid[]))
                        """)
                .param("sessionId", sessionId).param("ids", documentIds.toArray(UUID[]::new)).param("pinNo", pinNo)
                .update();
    }

    /** Of the given documents, those that are not documents of the project. */
    public List<UUID> notInProject(UUID projectId, Collection<UUID> documentIds) {
        if (documentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT id FROM unnest(CAST(:ids AS uuid[])) AS ids (id)
                        WHERE NOT EXISTS (SELECT 1 FROM gata_documents d WHERE d.id = ids.id AND d.project_id = :projectId)
                        ORDER BY id
                        """)
                .param("ids", documentIds.toArray(UUID[]::new)).param("projectId", projectId)
                .query(UUID.class).list();
    }

    // -----------------------------------------------------------------------
    // Proposals
    // -----------------------------------------------------------------------

    /** Marks the session's PROPOSED proposals of earlier analyses SUPERSEDED. */
    public int supersede(UUID sessionId, int analysisNo) {
        return jdbc.sql("""
                        UPDATE gata_learning_proposals SET status = 'SUPERSEDED'
                        WHERE session_id = :sessionId AND analysis_no < :analysisNo AND status = 'PROPOSED'
                        """)
                .param("sessionId", sessionId).param("analysisNo", analysisNo).update();
    }

    public UUID insertProposal(UUID sessionId, int analysisNo, NewProposal p) {
        return jdbc.sql("""
                        INSERT INTO gata_learning_proposals (session_id, analysis_no, group_no, generator,
                            baseline_profile_id, train_score, holdout_score, baseline_train_score, baseline_holdout_score,
                            agreement, baseline_agreement, flags, evidence, source, definition, sha256,
                            generator_version, duration_ms, model, prompt_version, prompt_tokens, output_tokens)
                        VALUES (:sessionId, :analysisNo, :groupNo, :generator, :baseline, :train, :holdout, :baselineTrain,
                            :baselineHoldout, :agreement, :baselineAgreement, CAST(:flags AS text[]),
                            CAST(:evidence AS jsonb), :source, CAST(:definition AS jsonb), :sha256,
                            :generatorVersion, :durationMs, :model, :promptVersion, :promptTokens, :outputTokens)
                        RETURNING id
                        """)
                .param("sessionId", sessionId).param("analysisNo", analysisNo).param("groupNo", p.groupNo())
                .param("generator", p.generator().code()).param("baseline", p.baselineProfileId())
                .param("train", p.trainScore()).param("holdout", p.holdoutScore())
                .param("baselineTrain", p.baselineTrainScore()).param("baselineHoldout", p.baselineHoldoutScore())
                .param("agreement", p.agreement()).param("baselineAgreement", p.baselineAgreement())
                .param("flags", p.flags().stream().map(ProposalFlag::code).toArray(String[]::new))
                .param("evidence", p.evidence())
                .param("source", p.profile() == null ? null : p.profile().source())
                .param("definition", p.profile() == null ? null : p.profile().definition())
                .param("sha256", p.profile() == null ? null : p.profile().sha256())
                .param("generatorVersion", p.generatorVersion())
                .param("model", p.model() == null ? null : p.model().model())
                .param("promptVersion", p.model() == null ? null : p.model().promptVersion())
                .param("promptTokens", p.model() == null ? null : p.model().promptTokens())
                .param("outputTokens", p.model() == null ? null : p.model().outputTokens())
                .param("durationMs", p.durationMs())
                .query(UUID.class).single();
    }

    /** One proposal of the session; empty when there is none, or it belongs to another session. */
    public Optional<ProposalRow> proposal(UUID sessionId, UUID proposalId) {
        return jdbc.sql("""
                        SELECT %s
                        FROM gata_learning_proposals
                        WHERE session_id = :sessionId AND id = :proposalId
                        """.formatted(PROPOSAL_COLUMNS))
                .param("sessionId", sessionId).param("proposalId", proposalId).query(PROPOSAL).optional();
    }

    /**
     * Marks a proposal ACCEPTED with the profile it was saved as. Only a proposal still open to a
     * decision (PROPOSED, ACCEPTED or REJECTED) changes; false for a SUPERSEDED one, so a decision
     * never lands on a proposal a later analysis replaced, whatever was read before.
     */
    public boolean accept(UUID proposalId, UUID profileId) {
        return jdbc.sql("""
                        UPDATE gata_learning_proposals
                        SET status = 'ACCEPTED', accepted_profile_id = :profileId
                        WHERE id = :proposalId AND status IN ('PROPOSED', 'ACCEPTED', 'REJECTED')
                        """)
                .param("proposalId", proposalId).param("profileId", profileId).update() == 1;
    }

    /** Marks a proposal REJECTED and forgets the profile it was accepted as; false for a SUPERSEDED one. */
    public boolean reject(UUID proposalId) {
        return jdbc.sql("""
                        UPDATE gata_learning_proposals
                        SET status = 'REJECTED', accepted_profile_id = NULL
                        WHERE id = :proposalId AND status IN ('PROPOSED', 'ACCEPTED', 'REJECTED')
                        """)
                .param("proposalId", proposalId).update() == 1;
    }

    /**
     * The profiles of the session's accepted proposals, each once, by group and generator: the
     * candidates an apply without a list sets. Accepted proposals of earlier analyses count too,
     * since a later analysis supersedes only undecided ones.
     */
    public List<UUID> acceptedProfiles(UUID sessionId) {
        return jdbc.sql("""
                        SELECT accepted_profile_id
                        FROM gata_learning_proposals
                        WHERE session_id = :sessionId AND status = 'ACCEPTED'
                        GROUP BY accepted_profile_id
                        ORDER BY min(group_no), min(generator), accepted_profile_id
                        """)
                .param("sessionId", sessionId).query(UUID.class).list();
    }

    /**
     * Active documents of the project whose completed run recorded a profile that is not among
     * {@code candidates}, and that have no profile of their own: these get another profile on their
     * next run, whatever the scores. Documents whose recorded profile is a candidate may change too,
     * when another candidate scores better; finding those means building each document.
     */
    public int documentsOutsideCandidates(UUID projectId, List<UUID> candidates) {
        return jdbc.sql("""
                        SELECT count(*)
                        FROM gata_documents d
                        JOIN gata_ingestion_runs r ON r.id = d.active_run_id
                        WHERE d.project_id = :projectId AND d.status = :active AND d.extraction_profile_id IS NULL
                          AND r.extraction_profile_id IS NOT NULL
                          AND NOT (r.extraction_profile_id = ANY (CAST(:candidates AS uuid[])))
                        """)
                .param("projectId", projectId).param("active", DocumentStatus.ACTIVE.code())
                .param("candidates", candidates.stream().map(UUID::toString).toArray(String[]::new))
                .query(Integer.class).single();
    }

    /** The proposals of one analysis of the session, by group and generator. */
    public List<ProposalRow> proposals(UUID sessionId, int analysisNo) {
        return jdbc.sql("""
                        SELECT %s
                        FROM gata_learning_proposals
                        WHERE session_id = :sessionId AND analysis_no = :analysisNo
                        ORDER BY group_no, generator, created
                        """.formatted(PROPOSAL_COLUMNS))
                .param("sessionId", sessionId).param("analysisNo", analysisNo).query(PROPOSAL).list();
    }

    // -----------------------------------------------------------------------

    private static List<ProposalFlag> flags(ResultSet rs) throws SQLException {
        Array array = rs.getArray("flags");
        if (array == null) {
            return List.of();
        }
        return Arrays.stream((String[]) array.getArray()).map(ProposalFlag::valueOf).toList();
    }

    private static <E extends Enum<E>> @Nullable E coded(@Nullable String code, Class<E> type) {
        return code == null ? null : Enum.valueOf(type, code);
    }

    private static Instant required(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column).toInstant();
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
