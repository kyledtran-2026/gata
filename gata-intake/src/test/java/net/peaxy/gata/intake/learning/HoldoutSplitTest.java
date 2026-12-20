package net.peaxy.gata.intake.learning;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HoldoutSplitTest {

    private static List<UUID> documents(int n) {
        return IntStream.range(0, n).mapToObj(i -> UUID.nameUUIDFromBytes(("doc-" + i).getBytes())).toList();
    }

    private static long holdouts(Map<UUID, SampleRole> roles) {
        return roles.values().stream().filter(SampleRole.HOLDOUT::equals).count();
    }

    @Test
    void aThirdIsHeldOutAndAtLeastOne() {
        assertEquals(1, holdouts(HoldoutSplit.roles(documents(4), 0.33)));
        assertEquals(2, holdouts(HoldoutSplit.roles(documents(6), 0.33)));
        assertEquals(3, holdouts(HoldoutSplit.roles(documents(10), 0.33)));
        assertEquals(1, holdouts(HoldoutSplit.roles(documents(5), 0.1)), "at least one");
    }

    @Test
    void aGroupOfThreeOrFewerHasNoHoldout() {
        for (int n = 0; n <= 3; n++) {
            assertEquals(0, holdouts(HoldoutSplit.roles(documents(n), 0.33)), n + " samples");
        }
    }

    @Test
    void theSameGroupSplitsTheSameWayInAnyOrder() {
        List<UUID> group = documents(9);
        List<UUID> shuffled = new ArrayList<>(group);
        Collections.shuffle(shuffled, new java.util.Random(7));

        Map<UUID, SampleRole> first = HoldoutSplit.roles(group, 0.33);
        Map<UUID, SampleRole> second = HoldoutSplit.roles(shuffled, 0.33);

        group.forEach(id -> assertEquals(first.get(id), second.get(id), id.toString()));
        assertEquals(shuffled, List.copyOf(second.keySet()), "roles come back in the order given");
    }

    @Test
    void theHashIsTheSameEverywhere() {
        UUID id = UUID.fromString("0193c0de-0000-7000-8000-000000000001");
        assertEquals(HoldoutSplit.hash(id), HoldoutSplit.hash(UUID.fromString(id.toString())));
        assertTrue(HoldoutSplit.hash(id).matches("[0-9a-f]{64}"));
    }

    @Test
    void aShareAboveHalfIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> HoldoutSplit.roles(documents(6), 0.6));
        assertThrows(IllegalArgumentException.class, () -> HoldoutSplit.roles(documents(6), -0.1));
    }
}
