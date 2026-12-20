package net.peaxy.gata.intake.learning;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Which samples of a group the generators see (TRAIN) and which only score their proposals
 * (HOLDOUT), so a rule tuned to the training samples is caught on documents it never saw.
 *
 * <p>The holdout is chosen by hashing each document id, not at random, so the same group splits the
 * same way in every analysis: comparing two analyses, or the two generators, compares them on the
 * same documents. A group of {@link #MIN_GROUP_WITH_HOLDOUT} or more keeps {@code share} of its
 * samples back, rounded, and at least one; a smaller group has no holdout, and its proposals are
 * flagged {@link ProposalFlag#UNVALIDATED}, because taking one of three samples away would leave too
 * little to learn from.
 */
public final class HoldoutSplit {

    /** The smallest group that keeps a holdout sample. */
    static final int MIN_GROUP_WITH_HOLDOUT = 4;

    private HoldoutSplit() {
    }

    /**
     * Each document of the group with its role, in the order given.
     *
     * @param share between 0 and 0.5; at least one sample is held out from a group large enough
     */
    public static Map<UUID, SampleRole> roles(List<UUID> group, double share) {
        if (share < 0 || share > 0.5) {
            throw new IllegalArgumentException("holdout share must be between 0 and 0.5: " + share);
        }
        int holdout = holdoutSize(group.size(), share);
        List<UUID> held = group.stream()
                .sorted(Comparator.comparing(HoldoutSplit::hash).thenComparing(UUID::compareTo))
                .limit(holdout)
                .toList();
        Map<UUID, SampleRole> roles = new LinkedHashMap<>();
        group.forEach(id -> roles.put(id, held.contains(id) ? SampleRole.HOLDOUT : SampleRole.TRAIN));
        return roles;
    }

    /** How many of a group of {@code size} are held out. */
    static int holdoutSize(int size, double share) {
        return size < MIN_GROUP_WITH_HOLDOUT ? 0 : Math.max(1, (int) Math.round(size * share));
    }

    /** SHA-256 of the id's text form: spread evenly, and the same on every instance and JVM. */
    static String hash(UUID id) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(id.toString().getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java platform", e);
        }
    }
}
