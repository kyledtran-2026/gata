
package local.kdt.gata.rag;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import java.util.List;
import java.util.Map;

@Data
public class MinerUContentDTO {
    private List<PageDTO> pages;

    @Data
    public static class PageDTO {
        private List<BlockDTO> blocks;
    }

    @Data
    public static class BlockDTO {
        private String type;
        private Object content; // Can be String, List, or Map depending on type
        private List<Integer> bbox;
        private Map<String, Object> metadata;

        public String getTextContent() {
            if (content instanceof String) return (String) content;
            // Logic for lists/tables would go here, handled by the converter
            return "";
        }
    }
}