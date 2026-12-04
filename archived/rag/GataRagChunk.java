
package local.kdt.gata.rag;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "gata_rag_chunks")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GataRagChunk {

    @Id
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @NotNull
    @Column(name = "filename", nullable = false)
    private String filename;

    @NotNull
    @Column(name = "chunk_type", nullable = false, length = 32)
    private String chunkType;

    @NotNull
    @Column(name = "content", columnDefinition = "TEXT", nullable = false)
    private String content;

    @Column(name = "content_raw", columnDefinition = "TEXT")
    private String contentRaw;

    @Column(name = "embedding_model", nullable = false)
    @Builder.Default
    private String embeddingModel = "BAAI/bge-large-en-v1.5";

    @Column(name = "parent_id")
    private UUID parentId;

    @Column(name = "image_id")
    private UUID imageId;

    @Column(name = "page_start")
    private Integer pageStart;

    @Column(name = "page_end")
    private Integer pageEnd;

    @Column(name = "chunk_order")
    private Integer chunkOrder;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "section_path", columnDefinition = "text[]")
    private List<String> sectionPath;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "source_block_ids", columnDefinition = "uuid[]")
    private List<UUID> sourceBlockIds;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "bbox", columnDefinition = "jsonb")
    private Object bbox;

    @Column(name = "token_count")
    private Integer tokenCount;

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