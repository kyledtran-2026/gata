package net.peaxy.gata.core.release;

/** Constants of the release and feedback formats (claude/release-format.md). */
public final class ReleaseFormat {

    /** {@code format} of a release manifest. */
    public static final String RELEASE = "gata-release";
    /** {@code format} of a feedback bundle manifest. */
    public static final String FEEDBACK = "gata-feedback";
    /** The version this code writes, and the major version it reads. */
    public static final FormatVersion VERSION = new FormatVersion(1, 0, 0);
    /** Suffix of release and feedback package file names. */
    public static final String FILE_SUFFIX = ".gata.zip";

    private ReleaseFormat() {
    }
}
