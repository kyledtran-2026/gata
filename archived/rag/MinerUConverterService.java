
package local.kdt.gata.rag;

import local.kdt.gata.rag.model.RagBlockRepository;
import local.kdt.gata.rag.model.RagChunkRepository;
import local.kdt.gata.rag.model.RagDocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MinerUConverterService {

    // Constants from converter.py
    private static final int TARGET_TOKENS_MIN = 100;
    private static final int TARGET_TOKENS_MAX = 500;
    private static final int HARD_CAP_TOKENS = 1000;

    private final RagChunkRepository chunkRepository;
    private final RagBlockRepository blockRepository;
    private final RagDocumentRepository docRepository;

    @Transactional
    public void convertToRag(String filename, MinerUContentDTO content) {
        List<String> currentSectionPath = new ArrayList<>();
        List<GataRagChunk> pendingChunks = new ArrayList<>();
        int globalOrdinal = 0;

        for (int pageIdx = 0; pageIdx < content.getPages().size(); pageIdx++) {
            MinerUContentDTO.PageDTO page = content.getPages().get(pageIdx);

            for (MinerUContentDTO.BlockDTO block : page.getBlocks()) {
                // 1. Save raw block for audit (as per gata_rag_blocks table)
                saveRawBlock(filename, pageIdx, block);

                // 2. Extract text and handle hierarchy
                String text = processBlock(block, currentSectionPath);

                // 3. Chunking Logic (The core of converter.py)
                if (text != null && !text.isBlank()) {
                    globalOrdinal++;
                    processTextIntoChunks(filename, text, currentSectionPath, pageIdx, globalOrdinal, pendingChunks);
                }
            }
        }
        // Flush remaining chunks
        chunkRepository.saveAll(pendingChunks);
    }

    private String processBlock(MinerUContentDTO.BlockDTO block, List<String> sectionPath) {
        String type = block.getType();

        switch (type) {
            case "title":
                String title = block.getTextContent();
                sectionPath.add(title); // Update current hierarchy
                return title;
            case "paragraph":
                return block.getTextContent();
            case "table":
                return flattenTable(block.getContent());
            case "list":
                return flattenList(block.getContent());
            default:
                return null;
        }
    }

    private void processTextIntoChunks(String filename, String text, List<String> path, int page, int ordinal, List<GataRagChunk> pending) {
        int tokens = estimateTokens(text);

        if (tokens > HARD_CAP_TOKENS) {
            // Hard split: Split by paragraphs or fixed length
            List<String> splits = hardSplit(text);
            for (String split : splits) {
                pending.add(createChunk(filename, split, path, page, ordinal, "text"));
            }
        } else if (tokens < TARGET_TOKENS_MIN && !pending.isEmpty()) {
            // Merge: Append to last chunk if it's small
            GataRagChunk last = pending.get(pending.size() - 1);
            if (estimateTokens(last.getContent()) < TARGET_TOKENS_MAX) {
                last.setContent(last.getContent() + "\n" + text);
                return;
            }
        }

        pending.add(createChunk(filename, text, path, page, ordinal, "text"));
    }

    private GataRagChunk createChunk(String filename, String text, List<String> path, int page, int ordinal, String type) {
        return GataRagChunk.builder()
                .filename(filename)
                .content(text)
                .chunkType(type)
                .pageStart(page)
                .chunkOrder(ordinal)
                .sectionPath(new ArrayList<>(path))
                .embeddingModel("BAAI/bge-large-en-v1.5") // From application.yaml
                .build();
    }

    private String flattenTable(Object content) {
        // Logic from _TableHTMLParser in converter.py
        // In Java, if content is HTML, use Jsoup to extract text or convert to Markdown
        return content.toString();
    }

    private String flattenList(Object content) {
        if (content instanceof List) {
            return ((List<?>) content).stream()
                    .map(Object::toString)
                    .collect(Collectors.joining("\n- "));
        }
        return content.toString();
    }

    private int estimateTokens(String text) {
        // Heuristic: roughly 4 characters per token for English
        return text == null ? 0 : text.length() / 4;
    }

    private List<String> hardSplit(String text) {
        // Split by double newline to preserve paragraphs
        return Arrays.asList(text.split("\\n\\s*\\n"));
    }

    private void saveRawBlock(String filename, int pageIdx, MinerUContentDTO.BlockDTO block) {
        // Map to gata_rag_blocks table
        // blockRepository.save(...)
    }
}