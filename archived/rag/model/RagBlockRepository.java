package local.kdt.gata.rag.model;

import local.kdt.gata.rag.GataRagBlock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
public interface RagBlockRepository extends JpaRepository<GataRagBlock, UUID> {

    List<GataRagBlock> findByFilename(String filename);

    List<GataRagBlock> findByFilenameAndPageIdx(String filename, Integer pageIdx);

    List<GataRagBlock> findByFilenameAndBlockType(String filename, String blockType);

    @Query("SELECT b FROM GataRagBlock b WHERE b.filename = :filename ORDER BY b.pageIdx, b.blockIndex")
    List<GataRagBlock> findByFilenameOrdered(@Param("filename") String filename);

    @Modifying
    @Transactional
    void deleteByFilename(String filename);

    long countByFilename(String filename);
}