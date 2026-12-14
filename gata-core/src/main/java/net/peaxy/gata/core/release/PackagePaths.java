package net.peaxy.gata.core.release;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Every entry path of the release and feedback packages, built in one place, and the rule a path
 * must meet before a reader opens it or a loader writes it to disk.
 */
public final class PackagePaths {

    public static final String MANIFEST = "manifest.json";
    public static final String SIGNATURE = "manifest.sig";

    public static final String PROJECT = "data/project.json";
    public static final String DOCUMENTS = "data/documents.ndjson";
    public static final String SECTIONS = "data/sections.ndjson";
    public static final String CHUNKS = "data/chunks.ndjson";
    public static final String QUESTIONS = "data/questions.ndjson";
    public static final String IMAGES = "data/images.ndjson";
    public static final String CHUNK_IMAGES = "data/chunk-images.ndjson";
    public static final String EVALUATION = "data/evaluation.ndjson";

    public static final String CONTENT_VECTORS = "vectors/content.f16";
    public static final String QUESTION_VECTORS = "vectors/questions.f16";

    public static final String SOURCES = "files/sources/";
    public static final String CONVERTED = "files/converted/";
    public static final String IMAGE_FILES = "files/images/";

    /** The record file of a feedback bundle. */
    public static final String FEEDBACK = "feedback.ndjson";

    static final int MAX_PATH = 512;
    static final int MAX_FILE_NAME = 200;

    private static final Pattern EXTENSION = Pattern.compile("[a-z0-9]{1,12}");
    /** Names Windows refuses as files whatever their extension; a GATA-CHAT install may unpack there. */
    private static final Pattern WINDOWS_RESERVED = Pattern.compile("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?");
    private static final Set<Character> UNSAFE = Set.of('/', '\\', ':', '*', '?', '"', '<', '>', '|');

    private PackagePaths() {
    }

    /** {@code files/sources/<document id>/<original file name>}, the name made safe for any file system. */
    public static String source(UUID documentId, String originalFilename) {
        return SOURCES + Require.nonNull(documentId, "documentId") + "/" + safeFileName(originalFilename);
    }

    /** {@code files/converted/<document id>.pdf}: the PDF an Office document's page indexes refer to. */
    public static String converted(UUID documentId) {
        return CONVERTED + Require.nonNull(documentId, "documentId") + ".pdf";
    }

    /** {@code files/images/<sha256>.<ext>}: named by content, so a picture repeated on many pages is stored once. */
    public static String image(String sha256, String extension) {
        String ext = Require.nonNull(extension, "extension").toLowerCase(Locale.ROOT);
        if (!EXTENSION.matcher(ext).matches()) {
            throw new IllegalArgumentException("Invalid image extension: " + extension);
        }
        return IMAGE_FILES + Require.sha256(sha256, "sha256") + "." + ext;
    }

    /**
     * Whether the entry is stored rather than deflated: vectors, images, and source files are
     * already dense or compressed, and deflating them costs time for no gain.
     */
    public static boolean isStored(String path) {
        return path.startsWith("vectors/") || path.startsWith("files/");
    }

    /**
     * Returns the path when it is safe to open or to write below a directory: relative, at most
     * {@value #MAX_PATH} characters, {@code /} separated, without empty, {@code .} or {@code ..}
     * segments, backslashes, drive colons, or control characters. A zip may hold any name, so a
     * reader checks every name before use (zip slip).
     *
     * @throws IllegalArgumentException naming what is wrong
     */
    public static String requireSafe(String path) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("Empty package path");
        }
        if (path.length() > MAX_PATH) {
            throw new IllegalArgumentException("Package path longer than " + MAX_PATH + " characters: " + path);
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '\\' || c == ':') {
                throw new IllegalArgumentException("Unsafe character in package path: " + printable(path));
            }
        }
        if (path.startsWith("/")) {
            throw new IllegalArgumentException("Absolute package path: " + path);
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("Package path with an empty, \".\" or \"..\" segment: " + path);
            }
        }
        return path;
    }

    /**
     * A file name that is valid on Windows, Linux and macOS and keeps the original recognizable:
     * the last segment of the name, characters Windows refuses replaced by {@code _}, leading and
     * trailing dots and spaces removed, reserved device names prefixed, and the stem shortened so
     * the name fits {@value #MAX_FILE_NAME} characters with its extension. Letters of any script stay.
     */
    static String safeFileName(String name) {
        String s = name == null ? "" : name;
        s = s.substring(Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\')) + 1);
        StringBuilder out = new StringBuilder(s.length());
        s.codePoints().forEach(cp -> {
            boolean unsafe = Character.isISOControl(cp) || cp < 0x80 && UNSAFE.contains((char) cp);
            out.appendCodePoint(unsafe ? '_' : cp);
        });
        String clean = strip(out.toString());
        if (clean.isEmpty()) {
            clean = "source";
        }
        if (WINDOWS_RESERVED.matcher(clean).matches()) {
            clean = "_" + clean;
        }
        if (clean.length() > MAX_FILE_NAME) {
            int dot = clean.lastIndexOf('.');
            String ext = dot > 0 && clean.length() - dot <= 13 ? clean.substring(dot) : "";
            String stem = clean.substring(0, MAX_FILE_NAME - ext.length());
            // Do not cut a surrogate pair in half.
            if (Character.isHighSurrogate(stem.charAt(stem.length() - 1))) {
                stem = stem.substring(0, stem.length() - 1);
            }
            clean = strip(stem) + ext;
        }
        return clean;
    }

    private static String strip(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == '.' || s.charAt(start) == ' ')) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == '.' || s.charAt(end - 1) == ' ')) {
            end--;
        }
        return s.substring(start, end);
    }

    private static String printable(String s) {
        StringBuilder out = new StringBuilder();
        s.chars().forEach(c -> out.append(c < 0x20 || c == 0x7f ? String.format("\\u%04x", c) : String.valueOf((char) c)));
        return out.toString();
    }
}
