package net.peaxy.gata.intake.ingestion.step;

import net.peaxy.gata.intake.common.util.ContentTypeUtil;

import net.peaxy.gata.intake.objectstore.ObjectStoreService;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Extracts a MinerU result archive into the object store.
 *
 * <p>MinerU puts everything under a folder such as {@code <name>/auto/} (pipeline backend) or
 * {@code <name>/vlm/} (vision backend). The folder all entries share is removed, whatever it is,
 * so {@code images/} and the JSON files land directly under the target prefix. File names are not
 * changed, because MinerU's JSON files refer to the images by name.
 */
public final class MineruArchive {

    /** Limits against corrupt or malicious archives. */
    static final int MAX_ENTRIES = 50_000;
    static final long MAX_TOTAL_BYTES = 20L * 1024 * 1024 * 1024;

    public record Stats(int files, int images, long bytes) {
    }

    private MineruArchive() {
    }

    public static Stats extract(Path zip, String targetPrefix, ObjectStoreService store) throws IOException {
        try (ZipFile zipFile = new ZipFile(zip.toFile())) {
            List<ZipEntry> entries = new ArrayList<>();
            long total = 0;
            for (ZipEntry e : zipFile.stream().toList()) {
                if (e.isDirectory()) {
                    continue;
                }
                checkName(e.getName());
                entries.add(e);
                total += Math.max(e.getSize(), 0);
                if (entries.size() > MAX_ENTRIES || total > MAX_TOTAL_BYTES) {
                    throw new IOException("Archive exceeds " + MAX_ENTRIES + " files or " + MAX_TOTAL_BYTES + " bytes");
                }
            }
            String common = commonFolder(entries.stream().map(ZipEntry::getName).toList());

            int images = 0;
            long bytes = 0;
            for (ZipEntry e : entries) {
                String relative = e.getName().substring(common.length());
                String key = targetPrefix + relative;
                long size = e.getSize() >= 0 ? e.getSize() : sizeOf(zipFile, e);
                store.put(key, () -> open(zipFile, e), size, contentType(relative));
                bytes += size;
                if (relative.startsWith("images/")) {
                    images++;
                }
            }
            return new Stats(entries.size(), images, bytes);
        }
    }

    /** Longest folder prefix ("a/b/") shared by every name; empty if there is none. */
    static String commonFolder(List<String> names) {
        if (names.isEmpty()) {
            return "";
        }
        String prefix = names.getFirst().substring(0, names.getFirst().lastIndexOf('/') + 1);
        for (String name : names) {
            while (!prefix.isEmpty() && !name.startsWith(prefix)) {
                prefix = prefix.substring(0, prefix.lastIndexOf('/', prefix.length() - 2) + 1);
            }
        }
        return prefix;
    }

    static String contentType(String name) {
        return ContentTypeUtil.fromFilename(name);
    }

    private static void checkName(String name) throws IOException {
        if (name.startsWith("/") || name.contains("\\") || name.contains("..")
                || name.chars().anyMatch(c -> c < 0x20)) {
            throw new IOException("Unsafe entry name in archive: " + name);
        }
    }

    private static InputStream open(ZipFile zipFile, ZipEntry entry) {
        try {
            return zipFile.getInputStream(entry);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static long sizeOf(ZipFile zipFile, ZipEntry entry) throws IOException {
        try (InputStream in = zipFile.getInputStream(entry)) {
            return in.transferTo(java.io.OutputStream.nullOutputStream());
        }
    }

    static Path tempFile() throws IOException {
        return Files.createTempFile("mineru-", ".zip");
    }
}
