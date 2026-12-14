package net.peaxy.gata.core.release;

import net.peaxy.gata.core.embedding.Canary;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpaceInfoTest {

    @Test
    void carriesTheSpecsIdentity() {
        SpaceInfo space = ReleaseFixtures.space();
        assertEquals(ReleaseFixtures.spec().fingerprint(), space.fingerprint());
        assertEquals(ReleaseFixtures.spec().name(), space.name());
        assertEquals(4, space.dimension());
    }

    @Test
    void refusesAFingerprintThatIsNotItsSpecs() {
        SpaceInfo s = ReleaseFixtures.space();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new SpaceInfo(s.name(),
                "f".repeat(64), s.spec(), s.queryTemplate(), s.canaryInstruction(), s.vectorEncoding(), s.canaries(),
                s.minCanaryCosine()));
        assertTrue(e.getMessage().contains("not that of its spec"));
    }

    @Test
    void canaryReferencesSurviveBitForBit() {
        List<Canary> before = ReleaseFixtures.canaries();
        List<Canary> after = ReleaseFixtures.space().toCanaries();
        for (int i = 0; i < before.size(); i++) {
            assertArrayEquals(before.get(i).reference(), after.get(i).reference());
            assertEquals(before.get(i).role(), after.get(i).role());
            assertEquals(before.get(i).text(), after.get(i).text());
        }
    }

    @Test
    void canaryReferenceIsLittleEndianFloat32() {
        // 1.0f is 0x3F800000: little-endian bytes 00 00 80 3F, base64 "AACAPw==".
        assertEquals("AACAPw==", SpaceInfo.CanaryEntry.encode(new float[]{1.0f}));
        assertArrayEquals(new float[]{1.0f}, SpaceInfo.CanaryEntry.decode("AACAPw=="));
    }

    @Test
    void refusesCanariesThatCannotBeChecked() {
        EmbeddingSpec spec = ReleaseFixtures.spec();
        String q = ReleaseFixtures.QWEN_QUERY;
        assertThrows(IllegalArgumentException.class, () -> SpaceInfo.of(spec, q, "x", List.of(), 0.995));
        assertThrows(IllegalArgumentException.class, () -> SpaceInfo.of(spec, q, "x",
                List.of(new Canary(1, Canary.Role.DOCUMENT, "t", new float[]{1, 0, 0})), 0.995), "wrong dimension");
        assertThrows(IllegalArgumentException.class, () -> SpaceInfo.of(spec, q, "x",
                List.of(new Canary(2, Canary.Role.DOCUMENT, "t", new float[]{1, 0, 0, 0})), 0.995), "numbering");
        assertThrows(IllegalArgumentException.class, () -> SpaceInfo.of(spec, q, "x", ReleaseFixtures.canaries(), 0));
        assertThrows(IllegalArgumentException.class, () -> SpaceInfo.of(spec, q, "x", ReleaseFixtures.canaries(), 1.01));
        assertThrows(IllegalArgumentException.class, () -> new SpaceInfo.CanaryEntry(1, Canary.Role.QUERY, "t", "AAA"));
        assertThrows(IllegalArgumentException.class, () -> new SpaceInfo.CanaryEntry(1, Canary.Role.QUERY, "t",
                SpaceInfo.CanaryEntry.encode(new float[]{Float.NaN})));
    }

    @Test
    void buildsQueriesWithTheProjectsInstruction() {
        SpaceInfo space = ReleaseFixtures.space();
        assertEquals("Instruct: Find maintenance steps\nQuery:drain plug torque",
                space.querySpec("Find maintenance steps").apply("drain plug torque"));
        assertEquals("Given a question, retrieve passages that answer it", space.canaryQuerySpec().instruction());
        assertThrows(IllegalArgumentException.class, () -> space.querySpec(""), "the template needs an instruction");
    }
}
