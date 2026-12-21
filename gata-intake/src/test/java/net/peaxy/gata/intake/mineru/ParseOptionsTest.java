package net.peaxy.gata.intake.mineru;

import net.peaxy.gata.intake.mineru.MineruProperties.OcrMode;
import net.peaxy.gata.intake.mineru.MineruProperties.ParseOptions;
import net.peaxy.gata.intake.mineru.MineruProperties.Tier;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A document's override over the configured options, the enums' input forms, the request body,
 * and the codes against the CHECK constraints of V1_18 (which CodedValueVerifier also compares at
 * startup; here without a database).
 */
class ParseOptionsTest {

    private static final ParseOptions CONFIGURED = new ParseOptions(Tier.STANDARD, OcrMode.AUTO);

    @Test
    void noOverrideKeepsTheConfiguredOptions() {
        assertThat(CONFIGURED.withOverride(ParseOverride.NONE)).isEqualTo(CONFIGURED);
        assertThat(ParseOverride.NONE.isEmpty()).isTrue();
    }

    @Test
    void anOcrModeAloneKeepsTheConfiguredTier() {
        assertThat(CONFIGURED.withOverride(new ParseOverride(OcrMode.OCR, null)))
                .isEqualTo(new ParseOptions(Tier.STANDARD, OcrMode.OCR));
    }

    @Test
    void aTierAloneKeepsTheConfiguredOcrMode() {
        assertThat(CONFIGURED.withOverride(new ParseOverride(null, Tier.ADVANCED)))
                .isEqualTo(new ParseOptions(Tier.ADVANCED, OcrMode.AUTO));
    }

    @Test
    void anOverrideTierAppliesWhereTheServerWouldChoose() {
        ParseOptions serverChooses = new ParseOptions(null, OcrMode.AUTO);
        assertThat(serverChooses.withOverride(new ParseOverride(OcrMode.OCR, null)).tier()).isNull();
        assertThat(serverChooses.withOverride(new ParseOverride(null, Tier.BASIC)).tier()).isEqualTo(Tier.BASIC);
    }

    @Test
    void valuesAreReadInAnyCaseAndSentInLowerCase() {
        assertThat(OcrMode.parse("ocr")).isEqualTo(OcrMode.OCR);
        assertThat(OcrMode.parse(" Txt ")).isEqualTo(OcrMode.TXT);
        assertThat(Tier.parse("STANDARD")).isEqualTo(Tier.STANDARD);
        assertThat(OcrMode.OCR.value()).isEqualTo("ocr");
        assertThat(Tier.ADVANCED.value()).isEqualTo("advanced");
        assertThat(OcrMode.OCR.code()).isEqualTo("OCR");
    }

    @Test
    void unknownValuesNameTheKnownOnes() {
        assertThatThrownBy(() -> OcrMode.parse("scan"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown ocrMode 'scan'; use one of AUTO, TXT, OCR");
        assertThatThrownBy(() -> Tier.parse(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("tier must be one of FLASH, BASIC, STANDARD, ADVANCED");
    }

    @Test
    void theRequestBodyTakesEitherFieldInAnyCase() {
        JsonMapper json = JsonMapper.builder().build();
        assertThat(json.readValue("{\"ocrMode\":\"ocr\"}", ParseOverride.class))
                .isEqualTo(new ParseOverride(OcrMode.OCR, null));
        assertThat(json.readValue("{\"tier\":\"Advanced\",\"ocrMode\":null}", ParseOverride.class))
                .isEqualTo(new ParseOverride(null, Tier.ADVANCED));
        assertThat(json.readValue("{}", ParseOverride.class)).isEqualTo(ParseOverride.NONE);
        assertThatThrownBy(() -> json.readValue("{\"ocrMode\":\"scan\"}", ParseOverride.class))
                .isInstanceOf(JacksonException.class)
                .hasStackTraceContaining("use one of AUTO, TXT, OCR");
    }

    @Test
    void theResponseWritesTheCodes() {
        JsonMapper json = JsonMapper.builder().build();
        assertThat(json.writeValueAsString(new ParseOverride(OcrMode.OCR, null)))
                .isEqualTo("{\"ocrMode\":\"OCR\",\"tier\":null,\"empty\":false}");
    }

    @Test
    void theCodesAreTheValuesTheMigrationAllows() throws IOException {
        String sql = migration();
        assertThat(checkValues(sql, "gata_documents_parse_ocr_mode_ck")).isEqualTo(codes(OcrMode.values()));
        assertThat(checkValues(sql, "gata_ingestion_runs_parse_ocr_mode_ck")).isEqualTo(codes(OcrMode.values()));
        assertThat(checkValues(sql, "gata_documents_parse_tier_ck")).isEqualTo(codes(Tier.values()));
        assertThat(checkValues(sql, "gata_ingestion_runs_parse_tier_ck")).isEqualTo(codes(Tier.values()));
    }

    private static String migration() throws IOException {
        try (InputStream in = ParseOptionsTest.class.getResourceAsStream("/db/migration/V1_18__document_parse_options.sql")) {
            assertThat(in).as("V1_18 on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The IN list of the ADD CONSTRAINT that names the constraint. */
    private static List<String> checkValues(String sql, String constraint) {
        Matcher m = Pattern.compile("ADD CONSTRAINT " + constraint + "\\s+CHECK \\(\\w+ IN \\(([^)]*)\\)\\)").matcher(sql);
        assertThat(m.find()).as(constraint).isTrue();
        List<String> values = new ArrayList<>();
        Matcher literal = Pattern.compile("'([^']*)'").matcher(m.group(1));
        while (literal.find()) {
            values.add(literal.group(1));
        }
        return values;
    }

    private static List<String> codes(net.peaxy.gata.core.catalog.CodedValue[] values) {
        return Arrays.stream(values).map(net.peaxy.gata.core.catalog.CodedValue::code).toList();
    }
}
