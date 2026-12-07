package com.springairag.core.repository;

import com.springairag.core.entity.EmbedWidgetEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface EmbedWidgetRepository extends JpaRepository<EmbedWidgetEntity, Long> {

    Optional<EmbedWidgetEntity> findByWidgetKey(String widgetKey);

    Optional<EmbedWidgetEntity> findByWidgetKeyAndEnabledTrue(String widgetKey);

    List<EmbedWidgetEntity> findAllByOrderByWidgetKeyAsc();

    boolean existsByWidgetKey(String widgetKey);
}
