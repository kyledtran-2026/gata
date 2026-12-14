package net.peaxy.gata.core.release;

import net.peaxy.gata.core.util.Hashes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseRecordsTest {

    private static final UUID DOC = ReleaseFixtures.DOCUMENT;

    @Test
    void embeddedTextIsHeaderBlankLineText() {
        assertEquals("H\n\nbody", EmbedText.of("H", "body"));
        assertEquals("body", EmbedText.of("", "body"));
        // The value Postgres computes for gata_chunk_embed_text('H', 'body').
        assertEquals(Hashes.sha256Hex("H\n\nbody"), EmbedText.sha256("H", "body"));
    }

    @Test
    void chunkHashIsCheckedAgainstItsText() {
        ChunkRecord c = ReleaseFixtures.chunk();
        assertTrue(c.hashMatches());
        ChunkRecord edited = new ChunkRecord(c.id(), c.documentId(), c.documentVersion(), c.ordinal(), c.kind(),
                c.sectionNo(), c.sectionPath(), c.header(), c.text() + " ", c.tokenCount(), c.firstPageIdx(),
                c.lastPageIdx(), c.pageLabels(), c.embedSha256());
        assertFalse(edited.hashMatches(), "whitespace is part of what was embedded");
        assertEquals(new ChunkKey(DOC, 2, 7), c.key());
    }

    @Test
    void chunkRefusesImpossibleValues() {
        ChunkRecord c = ReleaseFixtures.chunk();
        assertThrows(IllegalArgumentException.class, () -> new ChunkRecord(c.id(), DOC, 2, 0, c.kind(), 0, "", "",
                "t", 1, 0, 0, List.of(), c.embedSha256()), "ordinal starts at 1");
        assertThrows(IllegalArgumentException.class, () -> new ChunkRecord(c.id(), DOC, 2, 1, c.kind(), 0, "", "",
                " ", 1, 0, 0, List.of(), c.embedSha256()), "blank text");
        assertThrows(IllegalArgumentException.class, () -> new ChunkRecord(c.id(), DOC, 2, 1, c.kind(), 0, "", "",
                "t", 1, 5, 4, List.of(), c.embedSha256()), "pages out of order");
        assertThrows(NullPointerException.class, () -> new ChunkRecord(c.id(), DOC, 2, 1, null, 0, "", "",
                "t", 1, 0, 0, List.of(), c.embedSha256()), "kind");
        assertEquals(List.of(), new ChunkRecord(c.id(), DOC, 2, 1, c.kind(), 0, "", "", "t", 1, 0, 0, null,
                EmbedText.sha256("", "t")).pageLabels(), "absent labels read as none");
    }

    @Test
    void questionHashIsOfItsText() {
        String text = "What torque is applied to the drain plug?";
        assertTrue(new QuestionRecord(ReleaseFixtures.CHUNK, 1, text, Hashes.sha256Hex(text)).hashMatches());
        assertFalse(new QuestionRecord(ReleaseFixtures.CHUNK, 1, text, ReleaseFixtures.SHA).hashMatches());
        assertThrows(IllegalArgumentException.class, () -> new QuestionRecord(ReleaseFixtures.CHUNK, 21, text,
                Hashes.sha256Hex(text)));
    }

    @Test
    void sectionTreeRules() {
        SectionRecord root = new SectionRecord(DOC, 0, null, "ROOT", null, "", "", "", 0, null, null, 1, 40, 0, 12);
        assertEquals(0, root.depth());
        assertThrows(IllegalArgumentException.class, () -> new SectionRecord(DOC, 0, 0, "ROOT", null, "", "", "", 0,
                null, null, null, null, null, null), "the root has no parent");
        assertThrows(IllegalArgumentException.class, () -> new SectionRecord(DOC, 3, null, "SECTION", "6-4", "T",
                "6-4 T", "T", 2, null, null, null, null, null, null), "only the root lacks a parent");
        assertThrows(IllegalArgumentException.class, () -> new SectionRecord(DOC, 3, 5, "SECTION", "6-4", "T",
                "6-4 T", "T", 2, null, null, null, null, null, null), "parent after child");
        assertThrows(IllegalArgumentException.class, () -> new SectionRecord(DOC, 3, 1, "SECTION", "6-4", "T",
                "6-4 T", "T", 2, 4, 6, 5, 9, 1, 2), "chunks outside the subtree");
        assertThrows(IllegalArgumentException.class, () -> new SectionRecord(DOC, 3, 1, "SECTION", "6-4", "T",
                "6-4 T", "T", 2, 4, null, 4, 9, 1, 2), "half a range");
    }

    @Test
    void documentPathsMustBeSafe() {
        DocumentRecord d = ReleaseFixtures.document();
        assertThrows(IllegalArgumentException.class, () -> new DocumentRecord(d.id(), 1, d.versionId(), d.runId(),
                d.title(), null, null, null, null, null, null, "x.pdf", null, true, "../x.pdf", null));
        assertThrows(IllegalArgumentException.class, () -> new DocumentRecord(d.id(), 1, d.versionId(), d.runId(),
                d.title(), null, null, d.id(), null, null, null, "x.pdf", null, true, null, null), "own parent");
    }

    @Test
    void imagesLiveUnderTheImageFolder() {
        String file = PackagePaths.image("c".repeat(64), "png");
        new ImageRecord(UUID.randomUUID(), DOC, 41, file, "c".repeat(64), "Figure 3-5", null, "DIAGRAM", null, 1240, 880);
        assertThrows(IllegalArgumentException.class, () -> new ImageRecord(UUID.randomUUID(), DOC, 41,
                "files/sources/x.png", "c".repeat(64), null, null, null, null, 10, 10));
    }

    @Test
    void evaluationQuestionsNeedSomethingThatAnswersThem() {
        assertThrows(IllegalArgumentException.class, () -> new EvaluationRecord.Expect(null, null, null,
                List.of("TM-1234.pdf")), "documents alone only narrow");
        assertEquals(List.of(), new EvaluationRecord.Expect(List.of("6-11"), null, null, null).documents());
    }

    @Test
    void projectQuestionCountIsBounded() {
        assertThrows(IllegalArgumentException.class, () -> new ProjectRecord(UUID.randomUUID(), "Manuals",
                "manuals-0194f2c3", null, "Find passages", 21));
        assertThrows(IllegalArgumentException.class, () -> new ProjectRecord(UUID.randomUUID(), "Manuals",
                "Manuals", null, "Find passages", 5), "object names are lowercase");
    }
}
