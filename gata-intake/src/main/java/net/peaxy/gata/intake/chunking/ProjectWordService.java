package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.ProjectWordRepository.WordRow;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The words a project adds to the spelling dictionary, for names and terms the dictionary lacks.
 *
 * <p>Like split-word decisions, the words belong to the project and take effect the next time
 * step 400 runs for a document; nothing is re-chunked here.
 */
@Service
public class ProjectWordService {

    /** Letters only, 3 to 64: what the letter-spacing repair can join, and what the word test looks up. */
    static final Pattern WORD = Pattern.compile("\\p{L}{3,64}");
    static final int MAX_NOTE = 500;

    private final ProjectWordRepository repository;

    public ProjectWordService(ProjectWordRepository repository) {
        this.repository = repository;
    }

    public List<WordRow> words(UUID projectId) {
        requireProject(projectId);
        return repository.forProject(projectId);
    }

    public WordRow add(UUID projectId, String word, @Nullable String note) {
        requireProject(projectId);
        return repository.upsert(projectId, word(word), note(note));
    }

    public void delete(UUID projectId, String word) {
        requireProject(projectId);
        if (!repository.delete(projectId, word(word))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " has no word \"" + word + "\"");
        }
    }

    /**
     * The word as stored, or 400. NFC first, so an accent typed as a separate mark is the same word
     * as the precomposed letter the cleaned document text holds.
     */
    static String word(@Nullable String value) {
        String word = value == null ? "" : Normalizer.normalize(value.strip(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        if (!WORD.matcher(word).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "\"" + value
                    + "\" is not a project word: letters only, 3 to 64 of them. Words of one or two letters come"
                    + " from the fixed short-word list, and part numbers are never joined, so neither needs adding.");
        }
        return word;
    }

    /** Blank is no note. */
    static @Nullable String note(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String note = value.strip();
        if (note.length() > MAX_NOTE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "note is longer than " + MAX_NOTE + " characters");
        }
        return note;
    }

    private void requireProject(UUID projectId) {
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
    }
}
