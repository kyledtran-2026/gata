package net.peaxy.gata.intake.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import net.peaxy.gata.intake.common.ObjectNames;
import net.peaxy.gata.core.util.UuidV7;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Columns shared by gata_customers and gata_projects: both are named, soft-deleted tenants with an
 * immutable object name.
 *
 * <p>Implements {@link Persistable} because the id is assigned in Java: without it, Spring Data
 * would see a non-null id, assume the row exists, and call merge (a SELECT, then an INSERT) instead
 * of persist.
 */
@MappedSuperclass
public abstract class TenantEntity implements Persistable<UUID> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "object_name", nullable = false, updatable = false, length = 120)
    private String objectName;

    @Column(name = "description", length = 2000)
    private String description;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata", nullable = false)
    private Map<String, Object> metadata = new LinkedHashMap<>();

    // Set by the column default and the update trigger. @Generated makes Hibernate read them back
    // (INSERT/UPDATE ... RETURNING on Postgres), so responses and _meta.json carry the database times.
    @Generated(event = EventType.INSERT)
    @Column(name = "created", insertable = false, updatable = false)
    private Instant created;

    @Generated(event = {EventType.INSERT, EventType.UPDATE})
    @Column(name = "updated", insertable = false, updatable = false)
    private Instant updated;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "disabled_at")
    private Instant disabledAt;

    @Column(name = "disabled_by", length = 100)
    private String disabledBy;

    @Column(name = "disabled_note", length = 2000)
    private String disabledNote;

    @Transient
    private boolean fresh;

    protected TenantEntity() {
        // for JPA
    }

    protected TenantEntity(String name, String description, Map<String, Object> metadata) {
        this.id = UuidV7.next();
        this.name = name;
        this.objectName = ObjectNames.forEntity(name, id);
        this.description = description;
        this.metadata = metadata == null ? new LinkedHashMap<>() : new LinkedHashMap<>(metadata);
        this.fresh = true;
    }

    /**
     * Applies the non-null values. The object name never changes, so stored keys stay valid after a rename.
     *
     * @return true if the display name changed (case included), which means _meta.json must be rewritten
     */
    boolean update(String newName, String newDescription, Map<String, Object> newMetadata) {
        boolean renamed = newName != null && !newName.equals(name);
        if (renamed) {
            name = newName;
        }
        if (newDescription != null) {
            // An empty string clears the description.
            description = newDescription.isEmpty() ? null : newDescription;
        }
        if (newMetadata != null) {
            metadata = new LinkedHashMap<>(newMetadata);
        }
        return renamed;
    }

    void softDelete(Instant at) {
        deletedAt = at;
    }

    /**
     * Disables the tenant. One that is disabled already keeps its time, key and note, so a repeated
     * request does not hide who disabled it first.
     *
     * @param by reference of the key that disables it
     * @return false when it was disabled already
     */
    boolean disable(Instant at, String by, String note) {
        if (disabledAt != null) {
            return false;
        }
        disabledAt = at;
        disabledBy = by;
        disabledNote = note == null || note.isBlank() ? null : note.strip();
        return true;
    }

    /** Enables the tenant; false when it was enabled already. */
    boolean enable() {
        if (disabledAt == null) {
            return false;
        }
        disabledAt = null;
        disabledBy = null;
        disabledNote = null;
        return true;
    }

    boolean isDisabled() {
        return disabledAt != null;
    }

    @PostPersist
    @PostLoad
    void markStored() {
        fresh = false;
    }

    @Override
    public boolean isNew() {
        return fresh;
    }

    @Override
    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getObjectName() {
        return objectName;
    }

    public String getDescription() {
        return description;
    }

    /** Read-only view. Not Map.copyOf, which rejects the null values JSON metadata may contain. */
    public Map<String, Object> getMetadata() {
        return Collections.unmodifiableMap(metadata);
    }

    public Instant getCreated() {
        return created;
    }

    public Instant getUpdated() {
        return updated;
    }

    public Instant getDisabledAt() {
        return disabledAt;
    }

    public String getDisabledBy() {
        return disabledBy;
    }

    public String getDisabledNote() {
        return disabledNote;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }
}
