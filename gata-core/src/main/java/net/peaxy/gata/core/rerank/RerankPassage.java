package net.peaxy.gata.core.rerank;

import net.peaxy.gata.core.facet.DocumentFacet;
import net.peaxy.gata.core.facet.FacetKind;
import net.peaxy.gata.core.release.EmbedText;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * The text a chunk is reranked as: what its document covers, then header and text as they are embedded.
 *
 * <pre>
 * Covers: Peterbilt 325, 330, 337, 348
 * medium duty operators manual
 * 5-13 Lubrication
 *
 * Check the kingpin lock ...
 * </pre>
 *
 * <p>The first line tells the model what neither header nor text may say. It is written here and not
 * stored, so a corrected facet needs no new vector. The facets are sorted, because two applications
 * may read them in different order and the same chunk must give the same text in both.
 */
public final class RerankPassage {

    /**
     * Longest passage in characters. Part lists come near two characters a token, so this stays below
     * 3,000 tokens; with query and prompt template that fits a server started with 4,096. The passage is
     * cut here and not by the server, which would cut the end of the prompt template with it.
     */
    public static final int MAX_CHARS = 6000;
    /** A document that covers more is described by its first ones. */
    static final int MAX_VALUES = 20;

    private RerankPassage() {
    }

    /** @param facets the facets of the chunk's document that search may use; may be empty */
    public static String of(Collection<DocumentFacet> facets, String header, String text) {
        String covers = covers(facets);
        String body = EmbedText.of(header, text);
        return cut(covers.isEmpty() ? body : covers + "\n" + body, MAX_CHARS);
    }

    /** "Covers: Peterbilt 325, 330; PACCAR PX-9 (2017)"; empty when no model or component is known. */
    static String covers(Collection<DocumentFacet> facets) {
        List<String> parts = new ArrayList<>();
        List<String> models = values(facets, FacetKind.MODEL);
        if (!models.isEmpty()) {
            List<String> makes = values(facets, FacetKind.MAKE);
            parts.add((makes.isEmpty() ? "" : String.join("/", makes) + " ") + String.join(", ", models));
        }
        List<String> components = values(facets, FacetKind.COMPONENT);
        if (!components.isEmpty()) {
            parts.add(String.join(", ", components));
        }
        if (parts.isEmpty()) {
            return "";
        }
        List<String> years = values(facets, FacetKind.YEAR);
        return "Covers: " + String.join("; ", parts) + (years.isEmpty() ? "" : " (" + String.join(", ", years) + ")");
    }

    private static List<String> values(Collection<DocumentFacet> facets, FacetKind kind) {
        return facets.stream().filter(f -> f.kind() == kind).map(DocumentFacet::value).distinct()
                .sorted(Comparator.naturalOrder()).limit(MAX_VALUES).toList();
    }

    /** Cut at a space, so no number is shown in part. */
    static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int space = text.lastIndexOf(' ', max);
        return text.substring(0, space > 0 ? space : max);
    }
}
