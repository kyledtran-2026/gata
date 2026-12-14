package net.peaxy.gata.intake.common.util;

import java.util.Locale;

/**
 * File name parsing. Replaces FileUtil and the name helpers that were in ContentTypeUtil and
 * ObjectNames, so each rule exists once.
 */
public final class FileNames {

    private FileNames() {
    }

    /**
     * The last path segment, for both / and \ separators. Browsers on Windows sometimes send the
     * full client path as the upload's file name.
     *
     * @throws IllegalArgumentException if nothing usable remains ("", ".", "..")
     */
    public static String filenameOnly(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("Missing file name");
        }
        String name = path.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).strip();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            throw new IllegalArgumentException("Invalid file name: " + path);
        }
        return name;
    }

    /**
     * Lowercase extension without the dot, or "" if there is none. A leading dot is not an
     * extension separator: ".gitignore" has no extension.
     */
    public static String extension(String filename) {
        if (filename == null) {
            return "";
        }
        String name = filename.substring(Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\')) + 1);
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    /** The file name without directory and extension: "a/Manual.v2.pdf" gives "Manual.v2". */
    public static String stem(String filename) {
        if (filename == null) {
            return "";
        }
        String name = filename.substring(Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\')) + 1);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
