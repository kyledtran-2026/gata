package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.facet.FacetKind;
import net.peaxy.gata.core.facet.FacetStatus;
import net.peaxy.gata.intake.facets.DocumentFacetRepository.DocumentRow;
import net.peaxy.gata.intake.facets.DocumentFacetRepository.FacetRow;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Reading and correcting document facets. Search uses a facet before anyone reviewed it, so review
 * corrects and never releases.
 *
 * <p>Nothing is deleted: a deleted proposal would come back the next time the model is asked, and a
 * rejected one does not.
 */
@Service
public class DocumentFacetService {

    static final int MAX_ALIASES = 20;
    static final int MAX_ALIAS = 100;

    /** A document with its facets and how the last asking went. */
    public record DocumentFacets(DocumentRow document, List<FacetRow> facets) {

        public DocumentFacets {
            facets = List.copyOf(facets);
        }
    }

    /** @param aliases other ways people write the value; left out, they are made from it */
    public record AddRequest(@Nullable FacetKind facet, @Nullable String value, @Nullable List<String> aliases) {
    }

    /**
     * Every field may be left out and then keeps its value. A new value confirms the facet unless a
     * status is given.
     *
     * <p>A new value is for another spelling of the same thing. A wrong model is rejected and the right
     * one added: the row is the only record of the wrong value, so without it the model could propose it again.
     */
    public record UpdateRequest(@Nullable FacetStatus status, @Nullable String value, @Nullable List<String> aliases) {
    }

    private final DocumentFacetRepository repository;

    public DocumentFacetService(DocumentFacetRepository repository) {
        this.repository = repository;
    }

    /** Every active document, also those without a matching facet, so a missing one is seen. */
    public List<DocumentFacets> forProject(UUID projectId, @Nullable FacetStatus status, @Nullable FacetKind facet) {
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
        List<DocumentRow> documents = repository.documents(projectId, null);
        Map<UUID, List<FacetRow>> facets = repository
                .facets(documents.stream().map(DocumentRow::documentId).toList(), status, facet).stream()
                .collect(Collectors.groupingBy(FacetRow::documentId));
        return documents.stream()
                .map(d -> new DocumentFacets(d, facets.getOrDefault(d.documentId(), List.of()))).toList();
    }

    public DocumentFacets forDocument(UUID documentId) {
        return new DocumentFacets(document(documentId), repository.facets(List.of(documentId), null, null));
    }

    /** Adds a facet, confirmed; one with the same meaning that was proposed or rejected becomes this one. */
    public FacetRow add(UUID documentId, AddRequest request) {
        document(documentId);
        if (request.facet() == null) {
            throw bad("facet is required");
        }
        String value = value(documentId, request.facet(), request.value());
        return repository.add(documentId, request.facet(), value, FacetText.key(value),
                request.aliases() == null ? FacetText.aliases(request.facet(), value) : aliases(request.aliases()));
    }

    public FacetRow update(UUID documentId, UUID facetId, UpdateRequest request) {
        if (request.status() == null && request.value() == null && request.aliases() == null) {
            throw bad("Give a status, a value or aliases");
        }
        if (request.status() == FacetStatus.PROPOSED) {
            throw bad("status must be CONFIRMED or REJECTED; PROPOSED is the model's");
        }
        FacetRow old = repository.find(documentId, facetId).orElseThrow(() -> notFound(documentId, facetId));
        String value = request.value() == null ? old.value() : value(documentId, old.facet(), request.value());
        boolean changed = !value.equals(old.value());
        List<String> aliases = request.aliases() != null ? aliases(request.aliases())
                : changed ? FacetText.aliases(old.facet(), value) : old.aliases();
        // Anything a person writes is kept from the next asking, which replaces PROPOSED rows.
        FacetStatus status = request.status() != null ? request.status()
                : old.status() == FacetStatus.REJECTED && !changed ? FacetStatus.REJECTED : FacetStatus.CONFIRMED;
        // The evidence backs the model's value, so a changed value is the reviewer's and has none.
        FacetRow row = new FacetRow(old.id(), documentId, old.facet(), value, aliases, status,
                changed ? FacetSource.REVIEWER : old.source(), changed ? null : old.evidence(), old.created(), old.updated());
        try {
            return repository.update(row, FacetText.key(value)).orElseThrow(() -> notFound(documentId, facetId));
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The document has " + old.facet() + " \"" + value
                    + "\" already; reject this facet instead");
        }
    }

    private String value(UUID documentId, FacetKind facet, @Nullable String given) {
        String value = given == null ? "" : FacetText.value(facet, given,
                facet == FacetKind.MODEL ? repository.makes(documentId) : List.of());
        if (FacetText.key(value).isEmpty()) {
            throw bad("value is required, with a letter or a digit");
        }
        if (value.length() > FacetText.MAX_VALUE) {
            throw bad("value is longer than " + FacetText.MAX_VALUE + " characters");
        }
        return value;
    }

    private static List<String> aliases(List<String> given) {
        Set<String> out = new LinkedHashSet<>();
        for (String alias : given) {
            String a = alias == null ? "" : FacetText.clean(alias);
            if (FacetText.key(a).isEmpty() || a.length() > MAX_ALIAS) {
                throw bad("An alias has 1 to " + MAX_ALIAS + " characters, with a letter or a digit");
            }
            out.add(a);
        }
        if (out.size() > MAX_ALIASES) {
            throw bad("At most " + MAX_ALIASES + " aliases");
        }
        return List.copyOf(out);
    }

    private DocumentRow document(UUID documentId) {
        return repository.documents(null, documentId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " not found"));
    }

    private static ResponseStatusException notFound(UUID documentId, UUID facetId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " has no facet " + facetId
                + "; a proposed one gets a new id when the document is asked about again");
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
