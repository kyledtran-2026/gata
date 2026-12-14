package net.peaxy.gata.core.release;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The name people use for a release: {@code <customer object_name>/<project object_name>/r<sequence>},
 * for example {@code acme-1a2b3c4d/manuals-5e6f7a8b/r14}. The object names are those of GATA's
 * object store layout, so the name matches the release's folder. Machines use the release id.
 *
 * <p>Object names cannot contain {@code /}, so the name parses back unambiguously. The file name
 * joins the parts with dots, which object names may contain, so it is never parsed: a package's
 * manifest is what identifies it.
 */
public record ReleaseName(String customer, String project, int sequence) {

    private static final Pattern FORM = Pattern.compile("([a-z0-9][a-z0-9._-]*)/([a-z0-9][a-z0-9._-]*)/r([1-9]\\d{0,8})");

    public ReleaseName {
        Require.objectName(customer, "customer");
        Require.objectName(project, "project");
        Require.positive(sequence, "sequence");
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static ReleaseName parse(String text) {
        Matcher m = text == null ? null : FORM.matcher(text);
        if (m == null || !m.matches()) {
            throw new IllegalArgumentException("Not a release name (customer/project/rN): " + text);
        }
        return new ReleaseName(m.group(1), m.group(2), Integer.parseInt(m.group(3)));
    }

    /** {@code acme-1a2b3c4d.manuals-5e6f7a8b.r14.gata.zip} */
    public String fileName() {
        return customer + "." + project + ".r" + sequence + ReleaseFormat.FILE_SUFFIX;
    }

    @JsonValue
    @Override
    public String toString() {
        return customer + "/" + project + "/r" + sequence;
    }
}
