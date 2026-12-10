package local.kdt.gata.search;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * A question set for {@code POST /api/v1/search/evaluate}, in YAML or JSON:
 * <pre>{@code
 * projects: [0195f0c2-...]
 * k: 20                      # results scored per question (default 20)
 * modes: [VECTOR, KEYWORD, HYBRID]   # default all three
 * questions:
 *   - id: torque-1
 *     question: What torque is applied to the drain plug?
 *     expect:
 *       pages: ["6-11"]          # page labels as printed in the document
 *       sections: ["6-4.3"]      # matched as a substring of the chunk's section path
 *       contains: ["35 lb-in"]   # matched as a substring of the chunk's header and text
 *       documents: [TM-1234.pdf] # optional: the chunk must also come from one of these
 * }</pre>
 * A chunk answers a question when it matches any of pages, sections, or contains, and, when
 * documents are given, comes from one of them. All matches ignore case.
 */
public record EvaluationSet(@Nullable List<UUID> projects, @Nullable Integer k, @Nullable List<SearchMode> modes,
                            @Nullable List<Question> questions) {

    public record Question(@Nullable String id, @Nullable String question, @Nullable Expect expect) {
    }

    public record Expect(@Nullable List<String> pages, @Nullable List<String> sections,
                         @Nullable List<String> contains, @Nullable List<String> documents) {

        public Expect {
            pages = clean(pages);
            sections = clean(sections);
            contains = clean(contains);
            documents = clean(documents);
        }

        /** Something a chunk can be checked against; documents alone count, as "any chunk of these". */
        public boolean isEmpty() {
            return pages.isEmpty() && sections.isEmpty() && contains.isEmpty() && documents.isEmpty();
        }

        private static List<String> clean(@Nullable List<String> values) {
            return values == null ? List.of()
                    : values.stream().filter(v -> v != null && !v.isBlank()).map(String::strip).toList();
        }
    }
}
