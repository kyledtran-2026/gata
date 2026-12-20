package net.peaxy.gata.intake.learning;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Renaming a profile on accept: only the top-level name line changes. */
class ProfileRenameTest {

    private static final String YAML = """
            # Induced by learning session 0193c0de, group 1
            # name: kept, being a comment

            name: 'induced-0193c0de-g1'
            description: 'Peterbilt Trucks service manuals'

            structure:
              headings:
                - name: 'chapter'
                  kind: 'CHAPTER'
            """;

    @Test
    void theTopLevelNameLineIsReplacedAndNothingElse() {
        String renamed = LearningProposalService.renamed(YAML, "peterbilt-service");

        assertEquals(YAML.replace("name: 'induced-0193c0de-g1'", "name: 'peterbilt-service'"), renamed);
    }

    @Test
    void theNameIsQuotedSoYamlReadsItAsText() {
        assertEquals("name: 'it''s: 1'\n", LearningProposalService.renamed("name: x\n", "it's: 1"));
        assertEquals("name: 'a'\r\ndescription: b\r\n",
                LearningProposalService.renamed("name: x\r\ndescription: b\r\n", "a"), "a CRLF file keeps its line ends");
    }

    @Test
    void aYamlWithoutATopLevelNameIsRefused() {
        assertThrows(LearningException.Invalid.class,
                () -> LearningProposalService.renamed("structure:\n  name: nested\n", "x"));
    }
}
