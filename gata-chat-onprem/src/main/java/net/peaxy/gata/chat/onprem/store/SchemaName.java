package net.peaxy.gata.chat.onprem.store;

import net.peaxy.gata.core.release.ReleaseName;

import java.util.regex.Pattern;

/**
 * The schema of a loaded release, such as {@code rel_manuals_5e6f7a8b_r14}.
 *
 * <p>A schema cannot be a bind parameter, so this name is put into SQL as text. The form checked here
 * is safe without quoting, and the constructor is the only way to get one, whether the name comes
 * from a manifest or from the catalog.
 */
record SchemaName(String value) {

    private static final Pattern FORM = Pattern.compile("rel_[a-z0-9_]{1,59}");
    /** Leaves room for {@code rel_} and {@code _r<up to 9 digits>} in Postgres' 63 characters. */
    private static final int MAX_PROJECT = 48;
    /** An object name ends with a separator and 8 characters of the project id, which make it unique. */
    private static final int ID_SUFFIX = 9;

    SchemaName {
        if (value == null || !FORM.matcher(value).matches()) {
            throw new IllegalArgumentException("Not a release schema name: " + value);
        }
    }

    /**
     * Built from the project's object name, so a person can tell schemas apart. A long name is cut
     * before the id at its end. The catalog's unique constraint covers what could still collide.
     */
    static SchemaName of(ReleaseName release) {
        String project = release.project().replaceAll("[^a-z0-9]", "_");
        if (project.length() > MAX_PROJECT) {
            project = project.substring(0, MAX_PROJECT - ID_SUFFIX) + project.substring(project.length() - ID_SUFFIX);
        }
        return new SchemaName("rel_" + project + "_r" + release.sequence());
    }

    @Override
    public String toString() {
        return value;
    }
}
