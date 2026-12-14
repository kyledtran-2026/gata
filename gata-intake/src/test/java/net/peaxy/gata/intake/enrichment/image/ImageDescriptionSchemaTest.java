package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.intake.enrichment.image.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageDescriptionSchemaTest {

    @Test
    void propertiesAndRequiredFollowTheFieldOrder() {
        Map<?, ?> properties = (Map<?, ?>) ImageDescription.SCHEMA.schema().get("properties");

        assertEquals(ImageDescription.FIELD_ORDER, properties.keySet().stream().map(String::valueOf).toList());
        assertEquals(ImageDescription.FIELD_ORDER, ImageDescription.SCHEMA.schema().get("required"));
    }

    @Test
    void kindIsChosenAfterWhatTheModelSees() {
        List<String> order = ImageDescription.FIELD_ORDER;

        assertTrue(order.indexOf("kind") > order.indexOf("description"));
        assertTrue(order.indexOf("kind") > order.indexOf("visibleText"));
    }

    @Test
    void serializedSchemaKeepsTheOrder() {
        // The server reads the order from the JSON text; a mapper sorting map keys would undo it.
        String json = JsonMapper.builder().build().writeValueAsString(ImageDescription.SCHEMA.schema());
        String props = json.substring(json.indexOf("\"properties\""));

        List<Integer> positions = new ArrayList<>();
        for (String field : ImageDescription.FIELD_ORDER) {
            positions.add(props.indexOf("\"" + field + "\":{"));
        }
        assertTrue(positions.stream().allMatch(p -> p >= 0), () -> "every field in " + props);
        assertEquals(positions.stream().sorted().toList(), positions, () -> "field order in " + props);
    }

    @Test
    void promptDefinesEveryKind() {
        ImageDescriptionProperties props = new ImageDescriptionProperties(48, 48, 2000, 1, 6144);
        String prompt = new ImageDescriber(null, props).userPrompt(ImageContext.none());

        Arrays.stream(ImageKind.values()).forEach(k ->
                assertTrue(prompt.contains(k.name() + ":"), () -> k + " has no definition in the prompt"));
        assertTrue(prompt.indexOf("TABLE:") > prompt.indexOf("DRAWING:"), "TABLE only after the kinds it is confused with");
    }
}
