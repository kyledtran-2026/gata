package net.peaxy.gata.intake.learning;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Splits a session's samples into document families: groups that one profile should serve
 * (claude/extraction-learning-plan.md, section 6).
 *
 * <ol>
 * <li><b>No structure.</b> A sample whose best profile scores below {@code noStructureScore} and
 *     finds fewer than {@code minHeadingsPerPage} sections per page has nothing to learn from (a
 *     volume of foldout drawings) and is left out.</li>
 * <li><b>Clear cases first.</b> Samples whose best profile is the same and leads the next by
 *     {@code sameProfileMargin} are joined before any distance is measured.</li>
 * <li><b>Clustering.</b> The two closest groups are joined, again and again, while they are closer
 *     than {@code groupDistance}. A group's distance to another is the mean distance between their
 *     samples (average linkage), so one odd sample does not pull two families together.</li>
 * <li><b>Small groups.</b> A group smaller than {@code minGroupSize} joins its nearest group of
 *     the same family, when that is closer than {@code smallGroupDistance}; otherwise it stays,
 *     flagged small. The same family means the same usual best profile (the one most of a group's
 *     samples score best with): distances alone cannot tell a stray of one family from a lone
 *     sample of another, since both sit some 0.6 to 0.75 from the nearest group.</li>
 * </ol>
 *
 * <p>Samples are compared by their features, a map of names to non-negative weights, with the
 * weighted Jaccard distance: 1 − Σ min / Σ max over the names either has. {@link SampleFeatures}
 * decides what the features are, so the grouping rules here stay the same as features are added.
 *
 * <p>A person's choices win: samples with the same pin are always in one group and samples with
 * different pins never are, and a pinned sample is never left out for lack of structure.
 *
 * <p>Pure and deterministic: the same samples in the same order give the same groups, numbered from
 * 1, the largest first and ties in the order of their first sample.
 */
public final class SampleGrouper {

    /** See the class description; {@link LearningProperties} holds the configured values. */
    public record Settings(double groupDistance, double smallGroupDistance, int minGroupSize, double noStructureScore,
                           double minHeadingsPerPage, double sameProfileMargin) {
    }

    /**
     * A sample as the grouper sees it.
     *
     * @param features        names to weights, all at least 0; see the class description
     * @param bestProfileId   the profile that scored it best; null when no profile was scored
     * @param bestScore       that profile's score
     * @param margin          how far the best score leads the second; 1 when only one profile was scored
     * @param headingsPerPage sections the best profile found, per page
     * @param pin             a person's group label; null when analysis decides
     */
    public record Candidate(UUID documentId, Map<String, Double> features, @Nullable UUID bestProfileId,
                            double bestScore, double margin, double headingsPerPage, @Nullable Integer pin) {

        public Candidate {
            features = Map.copyOf(features);
            features.forEach((name, weight) -> {
                if (!(weight >= 0)) { // also refuses NaN
                    throw new IllegalArgumentException("Feature " + name + " of " + documentId + " is " + weight
                            + "; weights must be at least 0");
                }
            });
        }
    }

    /** @param small fewer samples than minGroupSize, and no group near enough to join */
    public record Group(int groupNo, List<UUID> documents, boolean small) {

        public Group {
            documents = List.copyOf(documents);
        }
    }

    /** @param noStructure samples left out because they have no structure to learn from, in input order */
    public record Grouping(List<Group> groups, List<UUID> noStructure) {

        public Grouping {
            groups = List.copyOf(groups);
            noStructure = List.copyOf(noStructure);
        }
    }

    /** A group being built: its samples as positions in the input, in input order. */
    private static final class Cluster {
        final List<Integer> members = new ArrayList<>();
        @Nullable Integer pin;

        Cluster(int member, @Nullable Integer pin) {
            members.add(member);
            this.pin = pin;
        }

        int first() {
            return members.getFirst();
        }
    }

    private SampleGrouper() {
    }

    public static Grouping group(List<Candidate> candidates, Settings settings) {
        Set<UUID> seen = new HashSet<>();
        for (Candidate c : candidates) {
            if (!seen.add(c.documentId())) {
                throw new IllegalArgumentException("Document " + c.documentId() + " is a candidate twice");
            }
        }
        List<UUID> noStructure = new ArrayList<>();
        List<Cluster> clusters = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            Candidate c = candidates.get(i);
            if (c.pin() == null && c.bestScore() < settings.noStructureScore()
                    && c.headingsPerPage() < settings.minHeadingsPerPage()) {
                noStructure.add(c.documentId());
            } else {
                clusters.add(new Cluster(i, c.pin()));
            }
        }
        double[][] distance = distances(candidates);

        // A person's pins, then clear cases: same best profile with a lead.
        joinWhere(clusters, (a, b) -> a.pin != null && a.pin.equals(b.pin));
        joinWhere(clusters, (a, b) -> {
            UUID x = clearProfile(a, candidates, settings);
            return x != null && x.equals(clearProfile(b, candidates, settings)) && compatible(a, b);
        });

        // Average linkage while the closest pair is close enough.
        while (true) {
            int[] pair = closest(clusters, distance);
            if (pair == null || linkage(clusters.get(pair[0]), clusters.get(pair[1]), distance) >= settings.groupDistance()) {
                break;
            }
            join(clusters, pair[0], pair[1]);
        }

        // Small groups join their nearest group when it is near enough; smallest first, so the
        // smallest finds its home before larger small groups are considered.
        Set<Cluster> keptSmall = new HashSet<>();
        while (true) {
            Cluster small = clusters.stream()
                    .filter(c -> c.members.size() < settings.minGroupSize() && !keptSmall.contains(c))
                    .min(Comparator.<Cluster>comparingInt(c -> c.members.size()).thenComparingInt(Cluster::first))
                    .orElse(null);
            if (small == null) {
                break;
            }
            Cluster nearest = null;
            double best = Double.MAX_VALUE;
            UUID family = usualBest(small, candidates);
            for (Cluster other : clusters) {
                if (other == small || !compatible(small, other) || small.pin != null
                        || family == null || !family.equals(usualBest(other, candidates))) {
                    continue; // a group a person pinned stays as they made it, and families stay apart
                }
                double d = linkage(small, other, distance);
                if (d < best) {
                    best = d;
                    nearest = other;
                }
            }
            if (nearest != null && best < settings.smallGroupDistance()) {
                join(clusters, clusters.indexOf(nearest), clusters.indexOf(small));
            } else {
                keptSmall.add(small);
            }
        }

        clusters.forEach(c -> c.members.sort(Integer::compare));
        clusters.sort(Comparator.<Cluster>comparingInt(c -> -c.members.size()).thenComparingInt(Cluster::first));
        List<Group> groups = new ArrayList<>();
        for (int i = 0; i < clusters.size(); i++) {
            Cluster c = clusters.get(i);
            groups.add(new Group(i + 1, c.members.stream().map(m -> candidates.get(m).documentId()).toList(),
                    c.members.size() < settings.minGroupSize()));
        }
        return new Grouping(groups, noStructure);
    }

    /** Weighted Jaccard distance: 1 − Σ min / Σ max; 0 between two samples without features. */
    static double distance(Map<String, Double> a, Map<String, Double> b) {
        Set<String> names = new HashSet<>(a.keySet());
        names.addAll(b.keySet());
        double min = 0;
        double max = 0;
        for (String name : names) {
            double x = a.getOrDefault(name, 0.0);
            double y = b.getOrDefault(name, 0.0);
            min += Math.min(x, y);
            max += Math.max(x, y);
        }
        return max == 0 ? 0 : 1 - min / max;
    }

    private static double[][] distances(List<Candidate> candidates) {
        int n = candidates.size();
        double[][] d = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                d[i][j] = d[j][i] = distance(candidates.get(i).features(), candidates.get(j).features());
            }
        }
        return d;
    }

    /**
     * The best profile every sample of the group shares, each by at least sameProfileMargin; null
     * when they differ or one is a close call.
     */
    private static @Nullable UUID clearProfile(Cluster cluster, List<Candidate> candidates, Settings settings) {
        UUID profile = null;
        for (int m : cluster.members) {
            Candidate c = candidates.get(m);
            if (c.bestProfileId() == null || c.margin() < settings.sameProfileMargin()
                    || (profile != null && !profile.equals(c.bestProfileId()))) {
                return null;
            }
            profile = c.bestProfileId();
        }
        return profile;
    }

    /**
     * The best profile most of the group's samples share; on a tie, the one of the earliest sample.
     * Null when no sample has a best profile.
     */
    private static @Nullable UUID usualBest(Cluster cluster, List<Candidate> candidates) {
        Map<UUID, Integer> counts = new LinkedHashMap<>();
        for (int m : cluster.members) {
            UUID best = candidates.get(m).bestProfileId();
            if (best != null) {
                counts.merge(best, 1, Integer::sum);
            }
        }
        UUID usual = null;
        int most = 0;
        for (Map.Entry<UUID, Integer> e : counts.entrySet()) {
            if (e.getValue() > most) { // strictly: a tie keeps the earlier sample's profile
                usual = e.getKey();
                most = e.getValue();
            }
        }
        return usual;
    }

    /** Two groups may be joined unless they carry different pins. */
    private static boolean compatible(Cluster a, Cluster b) {
        return a.pin == null || b.pin == null || a.pin.equals(b.pin);
    }

    private interface Joinable {
        boolean test(Cluster a, Cluster b);
    }

    /** Joins every pair the rule accepts, comparing each group with the ones after it. */
    private static void joinWhere(List<Cluster> clusters, Joinable rule) {
        for (int i = 0; i < clusters.size(); i++) {
            for (int j = i + 1; j < clusters.size(); ) {
                if (rule.test(clusters.get(i), clusters.get(j))) {
                    join(clusters, i, j);
                } else {
                    j++;
                }
            }
        }
    }

    /** Moves the members of {@code from} into {@code into} and removes {@code from}. */
    private static void join(List<Cluster> clusters, int into, int from) {
        Cluster target = clusters.get(into);
        Cluster source = clusters.get(from);
        target.members.addAll(source.members);
        target.members.sort(Integer::compare);
        if (target.pin == null) {
            target.pin = source.pin;
        }
        clusters.remove(from);
    }

    /** The closest compatible pair as indexes (lower first); null when no pair may be joined. */
    private static int @Nullable [] closest(List<Cluster> clusters, double[][] distance) {
        int[] best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int i = 0; i < clusters.size(); i++) {
            for (int j = i + 1; j < clusters.size(); j++) {
                if (!compatible(clusters.get(i), clusters.get(j))) {
                    continue;
                }
                double d = linkage(clusters.get(i), clusters.get(j), distance);
                if (d < bestDistance) { // strictly less: ties keep the earliest pair
                    bestDistance = d;
                    best = new int[]{i, j};
                }
            }
        }
        return best;
    }

    /** Mean distance between the samples of two groups. */
    private static double linkage(Cluster a, Cluster b, double[][] distance) {
        double sum = 0;
        for (int x : a.members) {
            for (int y : b.members) {
                sum += distance[x][y];
            }
        }
        return sum / (a.members.size() * b.members.size());
    }
}
