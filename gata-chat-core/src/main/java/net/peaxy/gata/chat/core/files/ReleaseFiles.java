package net.peaxy.gata.chat.core.files;

import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleaseManifest.FileEntry;

import java.util.List;

/** Which entries of a package go to the {@link FileStore}: the images, source files and page files. */
public final class ReleaseFiles {

    /** Everything under it is a file to show or open; everything else is read into the release store. */
    private static final String FOLDER = "files/";

    private ReleaseFiles() {
    }

    public static List<FileEntry> of(ReleaseManifest manifest) {
        return manifest.files().stream().filter(f -> f.path().startsWith(FOLDER)).toList();
    }
}
