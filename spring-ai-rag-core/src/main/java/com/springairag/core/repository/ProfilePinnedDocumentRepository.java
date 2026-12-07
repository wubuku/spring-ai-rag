package com.springairag.core.repository;

import com.springairag.core.entity.ProfilePinnedDocumentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ProfilePinnedDocumentRepository extends JpaRepository<ProfilePinnedDocumentEntity, Long> {

    List<ProfilePinnedDocumentEntity> findAllByProfileIdOrderBySortOrderAscIdAsc(Long profileId);

    List<ProfilePinnedDocumentEntity> findAllByProfileIdAndEnabledTrueOrderBySortOrderAscIdAsc(Long profileId);

    Optional<ProfilePinnedDocumentEntity> findByProfileIdAndDocumentId(Long profileId, Long documentId);

    void deleteAllByProfileId(Long profileId);
}
