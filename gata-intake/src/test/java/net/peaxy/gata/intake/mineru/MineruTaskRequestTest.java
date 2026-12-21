package net.peaxy.gata.intake.mineru;

import net.peaxy.gata.intake.mineru.MineruProperties.OcrMode;
import net.peaxy.gata.intake.mineru.MineruProperties.ParseOptions;
import net.peaxy.gata.intake.mineru.MineruProperties.Tier;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The manifest of POST /v1/tasks, as MinerU receives it. */
class MineruTaskRequestTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aRequestedTierAndTheOcrModeAreSentInLowerCase() {
        Map<String, Object> body = MineruService.taskRequest("Peterbilt-579-Operators.pdf", 1234,
                new ParseOptions(Tier.STANDARD, OcrMode.OCR));

        // Compared as trees: the file entry is a Map.of, whose key order is not fixed.
        assertThat(json.readTree(json.writeValueAsString(body))).isEqualTo(json.readTree("""
                {"files":[{"file_name":"Peterbilt-579-Operators.pdf","bytes":1234}],"tier":"standard",\
                "ocr_mode":"ocr","output_formats":["default"]}"""));
    }

    @Test
    void withoutATierTheServerChooses() {
        Map<String, Object> body = MineruService.taskRequest("a.pdf", 1, new ParseOptions(null, OcrMode.AUTO));

        assertThat(body).doesNotContainKey("tier")
                .containsEntry("ocr_mode", "auto")
                .containsEntry("output_formats", List.of("default"));
    }
}
