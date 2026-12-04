package local.kdt.gata.rag.model;

import local.kdt.gata.rag.GataRagImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RagImageRepository extends JpaRepository<GataRagImage, UUID> {

    List<GataRagImage> findByFilename(String filename);

    List<GataRagImage> findByFilenameAndPageIdx(String filename, Integer pageIdx);

    Optional<GataRagImage> findByFilenameAndImagePath(String filename, String imagePath);

    @Query("SELECT i FROM GataRagImage i WHERE i.filename = :filename AND i.vlmDescription IS NULL")
    List<GataRagImage> findPendingVlmProcessing(@Param("filename") String filename);

    @Modifying
    @Transactional
    void deleteByFilename(String filename);

    @Modifying
    @Transactional
    @Query("UPDATE GataRagImage i SET i.vlmDescription = :description, i.vlmModel = :model, i.updatedAt = CURRENT_TIMESTAMP WHERE i.id = :id")
    int updateVlmDescription(@Param("id") UUID id, @Param("description") String description, @Param("model") String model);

    long countByFilename(String filename);
}