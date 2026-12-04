package local.kdt.gata.rag.model;

import local.kdt.gata.rag.GataRagDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface RagDocumentRepository extends JpaRepository<GataRagDocument, UUID> {

    Optional<GataRagDocument> findByFilename(String filename);

    boolean existsByFilename(String filename);

    @Modifying
    @Transactional
    void deleteByFilename(String filename);

    @Modifying
    @Transactional
    @Query("UPDATE GataRagDocument d SET d.totalChunks = :count, d.updatedAt = CURRENT_TIMESTAMP WHERE d.filename = :filename")
    int updateTotalChunks(@Param("filename") String filename, @Param("count") int count);

    @Modifying
    @Transactional
    @Query("UPDATE GataRagDocument d SET d.totalImages = :count, d.updatedAt = CURRENT_TIMESTAMP WHERE d.filename = :filename")
    int updateTotalImages(@Param("filename") String filename, @Param("count") int count);
}