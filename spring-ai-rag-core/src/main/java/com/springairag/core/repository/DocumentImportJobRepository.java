package com.springairag.core.repository;

import com.springairag.core.entity.DocumentImportJobEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface DocumentImportJobRepository extends JpaRepository<DocumentImportJobEntity, Long> {

    Optional<DocumentImportJobEntity> findByJobUuid(String jobUuid);

    List<DocumentImportJobEntity> findTop50ByOrderByCreatedAtDesc();

    Optional<DocumentImportJobEntity> findFirstByCollectionKeyAndContentSha256AndStatusInOrderByCreatedAtDesc(
            String collectionKey, String contentSha256, List<String> statuses);

    @Query("SELECT j FROM DocumentImportJobEntity j WHERE "
            + "(j.status = 'QUEUED' OR (j.status = 'RUNNING' AND j.leaseExpiresAt < :now)) "
            + "AND j.attemptCount < :maxAttempts ORDER BY j.createdAt ASC")
    List<DocumentImportJobEntity> findClaimableJobs(
            @Param("now") Instant now,
            @Param("maxAttempts") int maxAttempts);

    /**
     * 无悲观锁 CAS 认领任务（严格遵守 verify-no-pessimistic-locks.sh 红线）。
     */
    @Modifying
    @Query("UPDATE DocumentImportJobEntity j SET j.status = 'RUNNING', j.leaseOwner = :owner, "
            + "j.leaseExpiresAt = :expiresAt, j.attemptCount = j.attemptCount + 1, "
            + "j.version = j.version + 1, j.updatedAt = :now "
            + "WHERE j.id = :id AND j.version = :expectedVersion "
            + "AND (j.status = 'QUEUED' OR (j.status = 'RUNNING' AND j.leaseExpiresAt < :now))")
    int tryClaimLease(
            @Param("id") Long id,
            @Param("expectedVersion") Long expectedVersion,
            @Param("owner") String owner,
            @Param("expiresAt") Instant expiresAt,
            @Param("now") Instant now);

    @Modifying
    @Query("UPDATE DocumentImportJobEntity j SET j.status = 'CANCELLED', j.leaseOwner = null, "
            + "j.leaseExpiresAt = null, j.version = j.version + 1, j.updatedAt = :now "
            + "WHERE j.jobUuid = :jobUuid AND j.status IN ('QUEUED', 'RUNNING')")
    int cancelByJobUuid(@Param("jobUuid") String jobUuid, @Param("now") Instant now);
}
