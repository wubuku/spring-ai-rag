package com.springairag.core.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * RAG document collection entity (supports multiple knowledge bases / multi-tenant isolation)
 */
@Entity
@Table(name = "rag_collection", indexes = {
    @Index(name = "idx_rag_col_enabled", columnList = "enabled"),
    @Index(name = "idx_rag_col_name", columnList = "name")
}, uniqueConstraints = {
    @UniqueConstraint(name = "uk_rag_collection_collection_key", columnNames = "collection_key")
})
public class RagCollection extends TenantPrivateEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * Stable caller-supplied external identity. It is never renamed or reused.
     */
    @Column(name = "collection_key", nullable = false, length = 128, updatable = false)
    private String collectionKey;

    /**
     * Optimistic locking version field.
     * Automatically incremented by Hibernate on each update.
     * Throws OptimisticLockException on concurrent modification.
     */
    @Version
    private Long version;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "embedding_model", length = 100)
    private String embeddingModel;

    @Column
    private Integer dimensions = 1024;

    @Column(name = "active_embedding_profile_id")
    private Long activeEmbeddingProfileId;

    @Column(nullable = false)
    private Boolean enabled = true;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Map<String, Object> metadata;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(nullable = false)
    private Boolean deleted = false;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @Column(name = "purged_at")
    private LocalDateTime purgedAt;

    @Column(name = "chat_commit_fence_version", nullable = false)
    private Long chatCommitFenceVersion = 0L;

    public RagCollection() {
    }

    // Getters and Setters

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    public String getCollectionKey() { return collectionKey; }
    public void setCollectionKey(String collectionKey) { this.collectionKey = collectionKey; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getEmbeddingModel() { return embeddingModel; }
    public void setEmbeddingModel(String embeddingModel) { this.embeddingModel = embeddingModel; }

    public Integer getDimensions() { return dimensions; }
    public void setDimensions(Integer dimensions) { this.dimensions = dimensions; }

    public Long getActiveEmbeddingProfileId() { return activeEmbeddingProfileId; }
    public void setActiveEmbeddingProfileId(Long value) { activeEmbeddingProfileId = value; }

    public Boolean getEnabled() { return enabled; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }

    public Map<String, Object> getMetadata() { return metadata; }
    public void setMetadata(Map<String, Object> metadata) { this.metadata = metadata; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public Boolean getDeleted() { return deleted; }

    public void setDeleted(Boolean deleted) { this.deleted = deleted; }

    public LocalDateTime getDeletedAt() { return deletedAt; }

    public void setDeletedAt(LocalDateTime deletedAt) { this.deletedAt = deletedAt; }

    public LocalDateTime getPurgedAt() { return purgedAt; }
    public void setPurgedAt(LocalDateTime purgedAt) { this.purgedAt = purgedAt; }

    public Long getChatCommitFenceVersion() { return chatCommitFenceVersion; }
    public void setChatCommitFenceVersion(Long value) { chatCommitFenceVersion = value; }
}
