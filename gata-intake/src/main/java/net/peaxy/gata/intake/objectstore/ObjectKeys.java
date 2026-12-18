package net.peaxy.gata.intake.objectstore;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Builds object keys for the layout in the Phase 1 design (section 4.1). All key construction goes
 * through here, so the layout is defined in one place.
 *
 * <p>Name arguments are the {@code object_name} columns of customers, projects, and documents;
 * they are checked against the same pattern the database enforces.
 */
public final class ObjectKeys {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    private static final Pattern EXT = Pattern.compile("[a-z0-9]{1,12}");

    private ObjectKeys() {
    }

    public static String customerPrefix(String customer) {
        return name(customer) + "/";
    }

    public static String projectPrefix(String customer, String project) {
        return customerPrefix(customer) + name(project) + "/";
    }

    public static String documentPrefix(String customer, String project, String document) {
        return projectPrefix(customer, project) + name(document) + "/";
    }

    public static String versionPrefix(String customer, String project, String document, int version) {
        return documentPrefix(customer, project, document) + "v" + positive(version) + "/";
    }

    public static String runPrefix(String customer, String project, String document, int version, int run) {
        return versionPrefix(customer, project, document, version) + "r" + positive(run) + "/";
    }

    /** {@code {prefix}_meta.json} for a customer, project, or document prefix. */
    public static String meta(String prefix) {
        return prefix + "_meta.json";
    }

    public static String source(String customer, String project, String document, int version, String ext) {
        if (ext == null || !EXT.matcher(ext).matches()) {
            throw new IllegalArgumentException("Invalid extension: " + ext);
        }
        return versionPrefix(customer, project, document, version) + "source/" + document + "." + ext;
    }

    public static String convertedPdf(String runPrefix, String document) {
        return runPrefix + "converted/" + name(document) + ".pdf";
    }

    public static String mineruPrefix(String runPrefix) {
        return runPrefix + "mineru/";
    }

    public static String mineruZip(String runPrefix) {
        return mineruPrefix(runPrefix) + "result.zip";
    }

    public static String mineruImagesPrefix(String runPrefix) {
        return mineruPrefix(runPrefix) + "images/";
    }

    /** Where step 210 writes the content list of a Markdown, text, CSV, or spreadsheet file. */
    public static String textPrefix(String runPrefix) {
        return runPrefix + "text/";
    }

    public static String phase2Prefix(String runPrefix) {
        return runPrefix + "phase2/";
    }

    public static String staging(String stagingPrefix, UUID id) {
        return stagingPrefix + id;
    }

    public static String exportBundle(String exportPrefix, UUID exportId) {
        return exportPrefix + exportId + ".tgz";
    }

    private static String name(String value) {
        if (value == null || !NAME.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid object name: " + value);
        }
        return value;
    }

    private static int positive(int n) {
        if (n <= 0) {
            throw new IllegalArgumentException("Version and run numbers start at 1: " + n);
        }
        return n;
    }
}
