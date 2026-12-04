package local.kdt.gata.rag;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "gata_rag_images",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_rag_images_doc_path",
                columnNames = {"filename", "image_path"}))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GataRagImage {

    @Id
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @NotNull
    @Column(name = "filename", nullable = false)
    private String filename;

    @NotNull
    @Column(name = "image_path", nullable = false)
    private String imagePath;                 // e.g. "images/abc123.jpg"

    @Column(name = "s3_key")
    private String s3Key;                     // full key if you want it

    @Column(name = "caption", columnDefinition = "TEXT")
    private String caption;

    @Column(name = "footnote", columnDefinition = "TEXT")
    private String footnote;

    @Column(name = "vlm_description", columnDefinition = "TEXT")
    private String vlmDescription;            // filled later by VLM stage

    @Column(name = "vlm_model", length = 128)
    private String vlmModel;

    @Column(name = "page_idx")
    private Integer pageIdx;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "bbox", columnDefinition = "jsonb")
    private List<Integer> bbox;

    @Column(name = "width")
    private Integer width;

    @Column(name = "height")
    private Integer height;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata", columnDefinition = "jsonb")
    @Builder.Default
    private Map<String, Object> metadata = Map.of();

    @Column(name = "created_at", nullable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private Instant updatedAt = Instant.now();

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID();
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (metadata == null) metadata = Map.of();
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }
}
