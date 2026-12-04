package local.kdt.gata.rag.model;

import jakarta.transaction.Transactional;
import local.kdt.gata.rag.GataRagChunk;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface RagChunkRepository extends JpaRepository<GataRagChunk, UUID> {

    @Query(value = "SELECT * FROM gata_rag_chunks WHERE filename = :filename", nativeQuery = true)
    List<GataRagChunk> findByFilename(@Param("filename") String filename);

    @Query(value = "SELECT * FROM gata_rag_chunks WHERE filename = :filename AND chunk_type = :type", nativeQuery = true)
    List<GataRagChunk> findByFilenameAndType(@Param("filename") String filename, @Param("type") String type);

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM gata_rag_chunks WHERE filename = :filename", nativeQuery = true)
    void deleteByFilename(@Param("filename") String filename);

    @Modifying
    @Transactional
    @Query(value = """
        INSERT INTO gata_rag_chunks 
        (id, filename, chunk_type, content, page_start, chunk_order, section_path, embedding_model) 
        VALUES (:id, :filename, :type, :content, :pageStart, :ordinal, :sectionPath, :model)
        """, nativeQuery = true)
    void insertChunk(
            @Param("id") UUID id,
            @Param("filename") String filename,
            @Param("type") String type,
            @Param("content") String content,
            @Param("pageStart") int pageStart,
            @Param("chunk_order") int ordinal,
            @Param("sectionPath") String[] sectionPath,
            @Param("model") String model
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = """
        UPDATE gata_rag_chunks 
        SET content = :content, 
            embedding = :embedding, 
            metadata = :metadata 
        WHERE id = :id
        """, nativeQuery = true)
    int updateChunkContent(
            @Param("id") UUID id,
            @Param("content") String content,
            @Param("embedding") Object embedding, // Use Object or specific vector type if available
            @Param("metadata") String metadata
    );
}