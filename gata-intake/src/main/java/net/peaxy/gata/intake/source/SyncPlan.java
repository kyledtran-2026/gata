package net.peaxy.gata.intake.source;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The decisions of a sync that need no I/O, so they can be unit tested: which documents a
 * complete listing retires, whether the retirement limit blocks that, and the order items are
 * ingested in.
 *
 * @param retire        documents to retire as MISSING (their descendants follow as PARENT)
 * @param blocked       documents the limit kept from being retired; 0 unless BLOCKED
 * @param blockedReason why the sync is BLOCKED; null when it is not
 */
public record SyncPlan(List<UUID> retire, int blocked, @Nullable String blockedReason) {

    /**
     * @param existing            the source's documents when the sync started
     * @param listed              external ids in the complete listing, failed items included: an
     *                            item that was listed but could not be fetched is still in the source
     * @param allowAll            allowRetire=all: no limit
     * @param maxShare            share of active documents one sync may retire
     * @param alwaysAllowed       retirements allowed whatever the share
     */
    public static SyncPlan retirements(Collection<SourceDocument> existing, Set<String> listed, boolean allowAll,
                                       double maxShare, int alwaysAllowed) {
        int active = 0;
        List<UUID> missing = new ArrayList<>();
        for (SourceDocument d : existing) {
            if (d.active()) {
                active++;
                if (!listed.contains(d.externalId())) {
                    missing.add(d.id());
                }
            }
        }
        if (missing.isEmpty() || allowAll) {
            return new SyncPlan(List.copyOf(missing), 0, null);
        }
        if (listed.isEmpty()) {
            return new SyncPlan(List.of(), missing.size(), "The source listed no items while it has " + active
                    + " active documents; retiring all of them needs allowRetire=all");
        }
        if (missing.size() > alwaysAllowed && missing.size() > maxShare * active) {
            return new SyncPlan(List.of(), missing.size(), "%d of %d active documents are missing from the listing, more than %.0f%%; retiring them needs allowRetire=all"
                    .formatted(missing.size(), active, maxShare * 100));
        }
        return new SyncPlan(List.copyOf(missing), 0, null);
    }

    /**
     * The listing in ingest order: by depth, parents before their children, so a child's parent
     * document exists when the child is stored. Within a depth the listing order is kept. An item
     * whose parent is not in the listing, or that is part of a parent cycle, counts as top level.
     */
    public static List<List<SourceRef>> waves(Collection<SourceRef> listing) {
        Map<String, SourceRef> byId = new LinkedHashMap<>();
        listing.forEach(r -> byId.putIfAbsent(r.externalId(), r));
        Map<String, Integer> depths = new HashMap<>();
        TreeMap<Integer, List<SourceRef>> waves = new TreeMap<>();
        for (SourceRef ref : byId.values()) {
            waves.computeIfAbsent(depth(ref, byId, depths), d -> new ArrayList<>()).add(ref);
        }
        return List.copyOf(waves.values());
    }

    private static int depth(SourceRef ref, Map<String, SourceRef> byId, Map<String, Integer> depths) {
        Integer known = depths.get(ref.externalId());
        if (known != null) {
            return known;
        }
        // Walk up iteratively; a cycle or a parent outside the listing ends the walk at depth 0.
        List<String> chain = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        SourceRef current = ref;
        int base = -1;
        while (current != null && seen.add(current.externalId())) {
            Integer d = depths.get(current.externalId());
            if (d != null) {
                base = d;
                break;
            }
            chain.add(current.externalId());
            current = current.parentExternalId() == null ? null : byId.get(current.parentExternalId());
        }
        for (int i = chain.size() - 1; i >= 0; i--) {
            depths.put(chain.get(i), ++base);
        }
        return depths.get(ref.externalId());
    }
}
