package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The first line of every chunk header of a document: what tells a chunk of one manual from the same
 * chunk of another. Step 400 and the baseline indexes that use its chunker write it alike.
 *
 * <p>The printed title alone does not do that. The operator's manuals of five trucks all print
 * "OPERATOR'S MANUAL", and with nothing else in front of their chunks a question about one truck
 * finds the others just as well. So the line starts with what the document is about:
 * <ol>
 * <li>its subject, when a person set one ("Peterbilt Model 520");</li>
 * <li>else, for a document without a printed id, its file name in words ("model 520 operators
 *     manual"). A printed id ("SG818-SZ-MMM-030") names the document already, and people search by it.</li>
 * </ol>
 * The printed id and title follow, unless they only repeat words already there.
 */
public final class DocumentLine {

    private static final Pattern SEPARATORS = Pattern.compile("[\\s_+]+");
    /** The number an upload form puts in front of a name: "1637661855_model_520_operators_manual". */
    private static final Pattern UPLOAD_NUMBER = Pattern.compile("^\\d{8,}[\\s_+-]+(?=\\S)");
    private static final Pattern UUID = Pattern.compile("\\p{XDigit}{8}(-\\p{XDigit}{4}){3}-\\p{XDigit}{12}");
    private static final Pattern EDGE_HYPHENS = Pattern.compile("^-+|-+$");

    private DocumentLine() {
    }

    /**
     * @param originalFilename the document's file name, or its title in the source it was synced from
     * @param subject          the document's subject; null when none was set
     */
    public static String of(StructuredDocument doc, String originalFilename, @Nullable String subject) {
        String id = doc.documentId() == null ? "" : doc.documentId().strip();
        String title = doc.title() == null ? "" : doc.title().strip();
        String printed = id.isEmpty() || title.contains(id) ? title : (id + " " + title).strip();
        String about = subject != null ? subject.strip() : id.isEmpty() ? fileWords(originalFilename) : "";
        if (about.isEmpty()) {
            return printed.isEmpty() ? FileNames.stem(originalFilename) : printed;
        }
        if (words(printed).containsAll(words(about))) {
            return printed; // as printed rather than as a file name when both say the same
        }
        return words(about).containsAll(words(printed)) ? about : about + ": " + printed;
    }

    /** An uploaded image prints no id or title: its subject and file name, or the file name alone. */
    static String ofImage(String originalFilename, @Nullable String subject) {
        String name = FileNames.stem(originalFilename);
        return subject == null ? name : subject.strip() + ": " + name;
    }

    /**
     * The file name as a person reads it: without extension, upload number and separators. Empty for
     * a name that says nothing: a single word ("scan0001"), numbers only, or a UUID. Hyphens inside a
     * word stay, because they belong to it ("12-speed", "px-9").
     */
    static String fileWords(String filename) {
        String stem = FileNames.stem(filename).strip();
        if (UUID.matcher(stem).matches()) {
            return "";
        }
        String text = Arrays.stream(SEPARATORS.split(UPLOAD_NUMBER.matcher(stem).replaceFirst("")))
                .map(w -> EDGE_HYPHENS.matcher(w).replaceAll(""))
                .filter(w -> !w.isEmpty())
                .collect(Collectors.joining(" "));
        boolean letters = text.codePoints().anyMatch(Character::isLetter);
        return letters && words(text).size() > 1 ? text : "";
    }

    /** Letters and digits in lower case, so "OPERATOR'S MANUAL" repeats "operators manual". */
    private static Set<String> words(String text) {
        List<String> parts = List.of(text.toLowerCase(Locale.ROOT).replaceAll("['’]", "").split("[^\\p{L}\\p{N}]+"));
        return parts.stream().filter(p -> !p.isEmpty()).collect(Collectors.toSet());
    }
}
