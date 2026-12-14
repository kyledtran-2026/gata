package net.peaxy.gata.core.release.feedback;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A line of {@code feedback.ndjson}: one answered query and what its user thought of it.
 *
 * <p>{@code ratedAt} is set exactly when the user gave anything: a rating, a comment, or a
 * judgment of a result. A query asked and never rated is still worth sending, because the
 * questions people ask become evaluation questions.
 *
 * @param spaceFingerprint the embedding space the query vector was made in
 * @param queryHash        {@code QuerySpec.sha256()} of the query format used
 * @param search           the retrieval settings
 * @param answerModel      the model that wrote the answer, as GATA-CHAT names it
 * @param rating           in the release's {@code feedback.ratingMin..ratingMax}; checked against the release
 * @param userRef          a pseudonymous id chosen by GATA-CHAT; never a name or an address
 * @param results          the chunks shown, by rank from 1
 */
public record FeedbackRecord(UUID feedbackId, UUID releaseId, String spaceFingerprint,
                             String queryHash, Instant askedAt, @Nullable Instant ratedAt, String query,
                             SearchSettings search, @Nullable String answer, @Nullable String answerModel,
                             @Nullable Integer rating, @Nullable String comment, @Nullable String userRef,
                             List<ResultRef> results) {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    static final int MAX_USER_REF = 200;

    public FeedbackRecord {
        Objects.requireNonNull(feedbackId, "feedbackId is required");
        Objects.requireNonNull(releaseId, "releaseId is required");
        sha256(spaceFingerprint, "spaceFingerprint");
        sha256(queryHash, "queryHash");
        Objects.requireNonNull(askedAt, "askedAt is required");
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query must not be blank");
        }
        Objects.requireNonNull(search, "search is required");
        results = results == null ? List.of() : List.copyOf(results);
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i).rank() != i + 1) {
                throw new IllegalArgumentException("results must be ranked 1.." + results.size() + " in order");
            }
        }
        boolean judged = rating != null || comment != null || results.stream().anyMatch(r -> r.relevant() != null);
        if (judged != (ratedAt != null)) {
            throw new IllegalArgumentException(judged
                    ? "ratedAt is required with a rating, a comment, or a judged result"
                    : "ratedAt without a rating, a comment, or a judged result");
        }
        if (ratedAt != null && ratedAt.isBefore(askedAt)) {
            throw new IllegalArgumentException("ratedAt is before askedAt");
        }
        // A cheap guard against an email address used as the user id; GATA-IN must never receive one.
        if (userRef != null && (userRef.isBlank() || userRef.length() > MAX_USER_REF || userRef.contains("@"))) {
            throw new IllegalArgumentException("userRef must be a pseudonymous id of at most " + MAX_USER_REF
                    + " characters, not an address");
        }
    }

    private static void sha256(String value, String name) {
        if (value == null || !SHA256.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must be 64 lowercase hex characters");
        }
    }
}
