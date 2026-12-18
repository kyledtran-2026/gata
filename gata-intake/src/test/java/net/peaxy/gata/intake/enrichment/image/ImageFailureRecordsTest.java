package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.core.llm.LlmCall.CapturedImage;
import net.peaxy.gata.core.llm.LlmCall;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.llm.failure.ItemLabels;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * How step 300 names a failed image in gata_llm_failures and where it says the image is kept, the
 * two things the failure API needs to send the request again.
 */
class ImageFailureRecordsTest {

    private static final ImageElement ELEMENT = new ImageElement(1234, "acme/r1/mineru/images/pump.jpg", "image/jpeg",
            216, null, "Figure 3-2 Hydraulic pump", null, "3 Hydraulics", ImageContext.none());

    @Test
    void itemIsKeyedByElementAndNamedByPageAndCaption() {
        ItemRef item = ImageRepository.item(ELEMENT);

        assertThat(item.type()).isEqualTo(ItemRef.Type.IMAGE);
        assertThat(item.key()).isEqualTo("element:1234");
        assertThat(item.elementIndex()).isEqualTo(1234);
        assertThat(item.pageIdx()).isEqualTo(216);
        assertThat(item.label()).isEqualTo("image element 1234, page 217 \"Figure 3-2 Hydraulic pump\"");
    }

    @Test
    void everyImageTheCallsSentIsTheElementsFile() {
        // A cut-off and its retry: two calls, the same image in both.
        List<FailedCall> calls = List.of(call("abc"), call("abc"));

        assertThat(ImageRepository.imageKeys(ELEMENT, calls))
                .containsExactlyEntriesOf(Map.of("abc", "acme/r1/mineru/images/pump.jpg"));
    }

    @Test
    void noCallsNoImages() {
        assertThat(ImageRepository.imageKeys(ELEMENT, List.of())).isEmpty();
    }

    @Test
    void labelWithoutPageOrCaption() {
        assertThat(ItemLabels.image(0, null, " ")).isEqualTo("image element 0");
    }

    private static FailedCall call(String sha256) {
        LlmCall call = new LlmCall(URI.create("http://vision:8000/v1"), "/chat/completions",
                JsonMapper.builder().build().createObjectNode(), List.of(CapturedImage.of(sha256, "image/jpeg", 10)),
                null, Duration.ofSeconds(1));
        return new FailedCall(FailedCall.Kind.TRUNCATED, "cut off", call);
    }
}
