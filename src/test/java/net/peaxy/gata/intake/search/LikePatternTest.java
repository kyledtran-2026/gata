package net.peaxy.gata.intake.search;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Codes become ILIKE substring patterns with the pattern characters escaped. */
class LikePatternTest {

    @Test
    void likePatternsEscapeWildcards() {
        assertEquals("%7552214%", ChunkSearchRepository.likePattern("7552214"));
        assertEquals("%A\\_B\\%%", ChunkSearchRepository.likePattern("A_B%"));
    }
}
