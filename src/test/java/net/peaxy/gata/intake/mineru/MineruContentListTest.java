package net.peaxy.gata.intake.mineru;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class MineruContentListTest {

    /** The shape MinerU writes: current field names, a legacy one, a string caption, and an unknown field. */
    private static final String SAMPLE = """
            [
              {"type": "text", "text": "Setup Manual", "text_level": 1, "page_idx": 0},
              {"type": "text", "text": "Read this first.", "page_idx": 0},
              {"type": "text", "text": "2 Installation", "text_level": 1, "page_idx": 3},
              {"type": "text", "text": "2.1 Cabling", "text_level": 2, "page_idx": 3},
              {"type": "text", "text": "Connect the WAN port to the modem.", "page_idx": 3},
              {"type": "image", "img_path": "images/abc.jpg", "image_caption": ["Figure 2-1", " Rear panel "],
               "image_footnote": [], "bbox": [10, 20, 300, 400], "page_idx": 3, "sub_type": "photo"},
              {"type": "footer", "text": "Page 4", "page_idx": 3},
              {"type": "text", "text": "Then power on the router.", "page_idx": 3},
              {"type": "image", "img_path": "images/def.png", "img_caption": "Figure 2-2", "page_idx": 4},
              {"type": "table", "img_path": "images/t1.jpg", "table_body": "<table/>", "page_idx": 4},
              {"type": "text", "text": "3 Configuration", "text_level": 1, "page_idx": 5},
              {"type": "image", "img_path": "", "page_idx": 5}
            ]
            """;

    private final MineruContentList list = MineruContentList.read(
            new ByteArrayInputStream(SAMPLE.getBytes(UTF_8)), JsonMapper.builder().build());

    @Test
    void readsBlocksAndIgnoresUnknownFields() {
        assertThat(list.blocks()).hasSize(12);
        MineruContentList.Block image = list.blocks().get(5);
        assertThat(image.isImage()).isTrue();
        assertThat(image.imgPath()).isEqualTo("images/abc.jpg");
        assertThat(image.caption()).isEqualTo("Figure 2-1 Rear panel");
        assertThat(image.footnote()).isNull();
        assertThat(image.bbox()).containsExactly(10.0, 20.0, 300.0, 400.0);
        assertThat(image.pageIdx()).isEqualTo(3);
    }

    @Test
    void acceptsLegacyFieldNamesAndSingleStrings() {
        assertThat(list.blocks().get(8).caption()).isEqualTo("Figure 2-2");
    }

    @Test
    void onlyImageBlocksWithAPathAreImages() {
        assertThat(list.blocks().stream().filter(MineruContentList.Block::isImage).map(MineruContentList.Block::imgPath))
                .containsExactly("images/abc.jpg", "images/def.png");
    }

    @Test
    void sectionPathsFollowHeadingLevels() {
        List<String> paths = list.sectionPaths();
        assertThat(paths.get(0)).isEqualTo("Setup Manual");
        assertThat(paths.get(2)).isEqualTo("2 Installation");
        assertThat(paths.get(5)).isEqualTo("2 Installation > 2.1 Cabling");
        assertThat(paths.get(11)).isEqualTo("3 Configuration");
    }

    @Test
    void nearbyTextSkipsFootersAndStopsAtTheLimit() {
        assertThat(list.nearbyText(5, 1000)).isEqualTo(String.join("\n",
                "Setup Manual", "Read this first.", "2 Installation", "2.1 Cabling",
                "Connect the WAN port to the modem.", "Then power on the router.", "3 Configuration"));
        // A small limit takes the closest block on each side only.
        assertThat(list.nearbyText(5, 10)).isEqualTo("Connect the WAN port to the modem.\nThen power on the router.");
    }

    @Test
    void keyFollowsTheSubmittedName() {
        assertThat(MineruContentList.key("c/p/doc/v1/r1/", "wnr854t_setup_manual"))
                .isEqualTo("c/p/doc/v1/r1/mineru/wnr854t_setup_manual_content_list.json");
    }
}