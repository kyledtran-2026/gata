package local.kdt.gata.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Container returned by the content_list_v2 parser.
 * Ready to be persisted via Spring Data repositories.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ContentListV2ParseResult {

    private String documentFilename;
    private String s3Folder;                  // optional context

    @Builder.Default
    private List<GataRagBlock> blocks = new ArrayList<>();

    @Builder.Default
    private List<GataRagImage> images = new ArrayList<>();

    private int pageCount;

    public int blockCount() {
        return blocks.size();
    }

    public int imageCount() {
        return images.size();
    }
}
