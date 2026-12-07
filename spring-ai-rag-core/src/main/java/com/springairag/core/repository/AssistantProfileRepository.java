package com.springairag.core.repository;

import com.springairag.core.entity.AssistantProfileEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AssistantProfileRepository extends JpaRepository<AssistantProfileEntity, Long> {

    Optional<AssistantProfileEntity> findByProfileKey(String profileKey);

    Optional<AssistantProfileEntity> findByProfileKeyAndEnabledTrue(String profileKey);

    List<AssistantProfileEntity> findAllByEnabledTrueAndExposeAsOpenAiModelTrueOrderByProfileKeyAsc();

    List<AssistantProfileEntity> findAllByOrderByProfileKeyAsc();

    boolean existsByProfileKey(String profileKey);
}
