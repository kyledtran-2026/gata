package net.peaxy.gata.intake.common.util;

import java.util.Map;
import java.util.Optional;

/**
 * Content type from a file extension. Use it for files GATA writes (MinerU artifacts, exports),
 * where the name is trustworthy. For uploads, detect the type from the content with Tika instead:
 * an extension says nothing about what a user's file really is.
 */
public final class ContentTypeUtil {

    public static final String DEFAULT = "application/octet-stream";

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("txt", "text/plain"),
            Map.entry("md", "text/markdown"),
            Map.entry("markdown", "text/markdown"),
            Map.entry("csv", "text/csv"),
            Map.entry("html", "text/html"),
            Map.entry("htm", "text/html"),
            Map.entry("css", "text/css"),
            Map.entry("js", "text/javascript"),
            Map.entry("json", "application/json"),
            Map.entry("jsonl", "application/jsonl"),
            Map.entry("xml", "application/xml"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("zip", "application/zip"),
            Map.entry("gz", "application/gzip"),
            Map.entry("tgz", "application/gzip"),
            Map.entry("7z", "application/x-7z-compressed"),
            Map.entry("rar", "application/vnd.rar"),
            Map.entry("doc", "application/msword"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xls", "application/vnd.ms-excel"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("ppt", "application/vnd.ms-powerpoint"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("bmp", "image/bmp"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("tif", "image/tiff"),
            Map.entry("tiff", "image/tiff"),
            Map.entry("mp3", "audio/mpeg"),
            Map.entry("wav", "audio/wav"),
            Map.entry("ogg", "audio/ogg"),
            Map.entry("mp4", "video/mp4"),
            Map.entry("webm", "video/webm"),
            Map.entry("mov", "video/quicktime"),
            Map.entry("avi", "video/x-msvideo"));

    private ContentTypeUtil() {
    }

    /** Content type for the file's extension, or {@link #DEFAULT}. */
    public static String fromFilename(String filename) {
        return fromExtension(FileNames.extension(filename)).orElse(DEFAULT);
    }

    /** Content type for an extension (any case, without the dot), if known. */
    public static Optional<String> fromExtension(String extension) {
        return extension == null || extension.isBlank()
                ? Optional.empty()
                : Optional.ofNullable(TYPES.get(FileNames.extension("x." + extension)));
    }

    public static boolean isImage(String contentType) {
        return contentType != null && contentType.startsWith("image/");
    }
}
