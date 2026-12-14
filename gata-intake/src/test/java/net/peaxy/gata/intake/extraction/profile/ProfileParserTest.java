package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.structure.LineRole;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProfileParserTest {

    @Test
    void builtInProfilesParse() {
        ExtractionProfile mil = TestProfiles.MIL_STD.profile();

        assertEquals("mil-std", mil.name());
        assertEquals(5, mil.structure().headings().size());
        assertTrue(mil.structure().prefixSequence());
        assertEquals(400, mil.chunking().targetTokens());
    }

    @Test
    void legalStyleProfileWorksWithoutCode() {
        ExtractionProfile legal = ProfileParser.parseYaml("""
                name: legal-test
                description: Contracts
                structure:
                  headings:
                    - kind: CHAPTER
                      pattern: '^ARTICLE\\s+(?<number>[IVXLC]+|\\d+)\\b[\\s.:-]*(?<title>.*)$'
                      in: [TITLE, PARAGRAPH]
                      depth: 1
                      heading: 'ARTICLE {number} {title}'
                    - kind: NUMBERED
                      pattern: '^(?:Section\\s+)?(?<number>(?<parts>\\d+(?:\\.\\d+){1,4}))\\.?\\s+(?<rest>[A-Z].*)$'
                      in: [TITLE, PARAGRAPH]
                      depthOffset: 0
                      runIn: true
                  noise:
                    - '(?i)^confidential$'
                """, TestProfiles.YAML);
        PatternConventions c = new PatternConventions(legal);

        LineRole.Heading article = assertInstanceOf(LineRole.Heading.class, c.classifyTitle("ARTICLE IV GOVERNING LAW"));
        assertEquals("ARTICLE IV GOVERNING LAW", article.title());
        LineRole.Heading section = assertInstanceOf(LineRole.Heading.class,
                c.classifyParagraph("Section 4.2 Rent. The Tenant shall pay rent monthly."));
        assertEquals("4.2", section.number());
        assertEquals(2, section.depth());
        assertEquals("Rent", section.title());
        assertEquals("The Tenant shall pay rent monthly.", section.runIn());
        assertInstanceOf(LineRole.Noise.class, c.classifyTitle("CONFIDENTIAL"));
        assertEquals(800, legal.chunking().maxTokens()); // chunking defaults apply
    }

    @Test
    void reportsEveryProblemWithItsPath() {
        ExtractionProfileException.Invalid e = assertThrows(ExtractionProfileException.Invalid.class, () ->
                ProfileParser.parseYaml("""
                        name: Bad Name
                        structure:
                          bodyTitle: ['x']
                          headings:
                            - kind: NUMBERED
                              pattern: '^(?<number>\\d+) (?<title>.*'
                              depth: 2
                            - kind: CHAPTER
                              pattern: '^CHAPTER (?<title>.*)$'
                              depth: 1
                              depthOffset: 1
                        chunking:
                          targetTokens: 900
                          maxTokens: 800
                        """, TestProfiles.YAML));

        List<String> problems = e.problems();
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("name:")));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("structure.bodyTitle: unknown key")));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("structure.headings[0].pattern: is not a valid regular expression")));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("structure.headings[1].pattern: needs a (?<number>")));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("structure.headings[1]: needs exactly one of depth or depthOffset")));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("structure.headings[1].heading: is required")));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("chunking.targetTokens")));
    }

    @Test
    void invalidYamlIsAProfileError() {
        assertThrows(ExtractionProfileException.Invalid.class, () -> ProfileParser.parseYaml("name: [unclosed", TestProfiles.YAML));
    }
}
