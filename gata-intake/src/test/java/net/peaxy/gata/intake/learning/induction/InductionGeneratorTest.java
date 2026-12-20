package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.learning.LearningProperties;
import net.peaxy.gata.intake.learning.ProfileGenerator.GeneratedProfile;
import net.peaxy.gata.intake.learning.ProfileGenerator.GenerationRequest;
import net.peaxy.gata.intake.learning.ProfileGenerator.TrainingDocument;
import net.peaxy.gata.intake.learning.ProposalGenerator;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The generator from content lists to a written profile, with a stand-in score: each heading rule
 * in the tree is worth 0.1, so every rule the inducer offers is taken. The real score is the
 * evaluator's (ProfileScoring), tested with the profiles it scores.
 */
class InductionGeneratorTest {

    private static final UUID SESSION = UUID.fromString("0193c0de-1111-7000-8000-000000000001");
    private static final LearningProperties.Induction PROPS = new LearningProperties.Induction(0.02, 300, 8);

    /** A chapter-dash manual: CHAPTER titles and run-in numbered paragraphs counting up. */
    private static ContentList manual(int chapter) {
        List<Block> blocks = new ArrayList<>();
        int i = 0;
        blocks.add(new Block.Title(new ElementRef(0, i++, BBox.NONE), RichText.of("CHAPTER " + chapter + " MAINTENANCE"), 1));
        for (int p = 1; p <= 6; p++) {
            blocks.add(new Block.Paragraph(new ElementRef(0, i++, BBox.NONE),
                    RichText.of(chapter + "-" + p + ". STEP " + p + ". Remove the cover and check the seal.")));
            blocks.add(new Block.Paragraph(new ElementRef(0, i++, BBox.NONE),
                    RichText.of("The pump is mounted on the frame with four bolts.")));
        }
        return new ContentList(List.of(new ContentList.Page(0, blocks)));
    }

    private static ContentList unnumbered() {
        return new ContentList(List.of(new ContentList.Page(0, List.of(
                new Block.Title(new ElementRef(0, 0, BBox.NONE), RichText.of("Introduction"), 1),
                new Block.Paragraph(new ElementRef(0, 1, BBox.NONE), RichText.of("Some text without numbers.")),
                new Block.Title(new ElementRef(0, 2, BBox.NONE), RichText.of("Installation"), 1)))));
    }

    @SuppressWarnings("unchecked")
    private static double rulesWorth(Map<String, Object> tree, List<ContentList> lists) {
        Map<String, Object> structure = (Map<String, Object>) tree.get("structure");
        return 0.2 + 0.1 * ((List<Object>) structure.get("headings")).size();
    }

    private static GenerationRequest request(List<ContentList> lists) {
        List<TrainingDocument> docs = new ArrayList<>();
        for (int i = 0; i < lists.size(); i++) {
            docs.add(new TrainingDocument(UUID.nameUUIDFromBytes(("doc" + i).getBytes()), "tm-" + i + ".pdf",
                    lists.get(i), false));
        }
        return new GenerationRequest(SESSION, 2, docs, InductionFixtures.chunking(), "mil-std", "name: mil-std\n");
    }

    @Test
    void writesTheProfileTheSearchChoseWithItsEvidence() {
        List<List<ContentList>> seen = new ArrayList<>();
        BiFunction<Map<String, Object>, List<ContentList>, Double> score = (tree, lists) -> {
            seen.add(lists);
            return rulesWorth(tree, lists);
        };
        List<ContentList> lists = List.of(manual(1), manual(2), manual(3));

        GeneratedProfile p = new InductionGenerator(PROPS, score).generate(request(lists), () -> {
        }).orElseThrow();

        assertEquals("induced-0193c0de-g2", p.name());
        assertTrue(p.source().startsWith("# Induced by learning session " + SESSION + ", group 2, from 3 training samples;"
                + " generator induction-1.\n"), p.source());
        assertTrue(p.source().contains("the group's best existing profile is mil-std."), p.source());
        assertTrue(p.source().contains("name: 'induced-0193c0de-g2'"), p.source());
        assertEquals("induced-0193c0de-g2", p.tree().get("name"));
        assertEquals(rulesWorth(p.tree(), lists), p.searchScore(), 1e-9);
        assertTrue(seen.stream().allMatch(l -> l.size() == 3 && l.get(0) == lists.get(0)),
                "every draft is scored on all the training documents");
        assertEquals(List.of("tm-0.pdf", "tm-1.pdf", "tm-2.pdf"), p.details().searchDocuments());
        assertEquals(3 + 18, p.details().candidates(), "three chapter titles and eighteen numbered paragraphs");
        assertEquals(seen.size(), p.details().evaluations());
        assertFalse(p.details().steps().isEmpty());
        assertTrue(p.details().steps().stream().anyMatch(s -> s.move().equals("add paragraph")),
                p.details().steps().toString());
    }

    @Test
    void theChunkingOfTheBaselineIsKept() {
        GeneratedProfile p = new InductionGenerator(PROPS, InductionGeneratorTest::rulesWorth)
                .generate(request(List.of(manual(1), manual(2))), () -> {
                }).orElseThrow();

        assertEquals(InductionFixtures.chunking(), p.tree().get("chunking"));
    }

    @Test
    void documentsWithoutNumberedHeadingsGiveNothingToPropose() {
        Optional<GeneratedProfile> p = new InductionGenerator(PROPS, InductionGeneratorTest::rulesWorth)
                .generate(request(List.of(unnumbered(), unnumbered())), () -> {
                });

        assertTrue(p.isEmpty());
    }

    @Test
    void rulesThatDoNotRaiseTheScoreGiveNothingToPropose() {
        Optional<GeneratedProfile> p = new InductionGenerator(PROPS, (tree, lists) -> 0.5)
                .generate(request(List.of(manual(1), manual(2))), () -> {
                });

        assertTrue(p.isEmpty());
    }

    @Test
    void theHeartbeatStopsIt() {
        RuntimeException lost = new RuntimeException("lease lost");
        RuntimeException thrown = assertThrows(RuntimeException.class, () ->
                new InductionGenerator(PROPS, InductionGeneratorTest::rulesWorth)
                        .generate(request(List.of(manual(1))), () -> {
                            throw lost;
                        }));

        assertSame(lost, thrown);
    }

    @Test
    void itMakesDeterministicProposals() {
        InductionGenerator g = new InductionGenerator(PROPS, InductionGeneratorTest::rulesWorth);

        assertEquals(ProposalGenerator.DETERMINISTIC, g.kind());
        assertEquals(InductionGenerator.VERSION, g.version());
    }
}
