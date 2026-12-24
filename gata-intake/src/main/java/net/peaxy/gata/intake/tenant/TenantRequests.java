package net.peaxy.gata.intake.tenant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Map;

/** Request bodies for customers and projects; both have the same fields. */
public final class TenantRequests {

    private TenantRequests() {
    }

    /** POST body. The name is required; description and metadata are optional. */
    public record Create(
            @NotBlank @Size(max = 200) String name,
            @Size(max = 2000) String description,
            Map<String, Object> metadata) {
    }

    /** Body of POST .../disable; the body and the note are optional. The note says why, for whoever enables it. */
    public record Disable(@Size(max = 2000) String note) {
    }

    /**
     * PUT body. Each field is optional: null leaves the value unchanged, so a caller can rename
     * without resending the metadata. An empty description clears it; metadata, when given,
     * replaces the whole object.
     */
    public record Update(
            // Null is allowed; a value must contain a non-blank character.
            @Size(max = 200) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") String name,
            @Size(max = 2000) String description,
            Map<String, Object> metadata) {
    }
}
