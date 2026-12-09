package com.springairag.core.kg;

import com.springairag.core.config.RagProperties;
import com.springairag.core.properties.RagKgProperties;
import com.springairag.core.tenant.TenantSql;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Lock-free CAS + lease coordinator for {@code rag_kg_extraction_job}.
 *
 * <p>Strictly avoids pessimistic row locks and advisory locks in compliance with
 * repository concurrency gates. Every write to {@code TENANT_PRIVATE} tables
 * explicitly supplies {@code tenant_id}.
 */
@Component
@ConditionalOnProperty(prefix = "rag.kg", name = "enabled", havingValue = "true")
public class KgProjectionJobWorker {

    private final JdbcTemplate jdbcTemplate;
    private final RagKgProperties.Worker workerProps;

    public KgProjectionJobWorker(JdbcTemplate jdbcTemplate, RagProperties ragProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.workerProps = ragProperties.getKg().getWorker();
    }

    @Transactional
    public UUID enqueueJob(
            long collectionId,
            long documentId,
            long documentRevision,
            String contentHash,
            String extractorVersion) {
        String tenantId = currentTenantId();
        // Cancel any superseded active job for this document before enqueuing the new revision
        jdbcTemplate.update("""
                UPDATE rag_kg_extraction_job
                SET status = 'CANCELLED',
                    lease_owner = NULL,
                    lease_expires_at = NULL,
                    version = version + 1,
                    updated_at = CURRENT_TIMESTAMP
                WHERE document_id = ?
                  AND status IN ('QUEUED', 'RUNNING')
                  AND (document_revision < ? OR content_hash <> ?)
                """, documentId, documentRevision, contentHash);

        List<UUID> existing = jdbcTemplate.queryForList("""
                SELECT id
                FROM rag_kg_extraction_job
                WHERE document_id = ?
                  AND status IN ('QUEUED', 'RUNNING')
                LIMIT 1
                """, UUID.class, documentId);
        if (!existing.isEmpty()) {
            return existing.getFirst();
        }

        UUID jobId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO rag_kg_extraction_job (
                    id, tenant_id, collection_id, document_id, document_revision,
                    content_hash, extractor_version, status, max_attempts
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 'QUEUED', ?)
                """,
                jobId, tenantId, collectionId, documentId, documentRevision,
                contentHash, extractorVersion, workerProps.getMaxAttempts());
        return jobId;
    }

    @Transactional
    public List<ClaimedJob> claimNextBatch(String leaseOwner, int batchSize, int leaseSeconds) {
        int effectiveBatch = Math.max(1, batchSize);
        int effectiveLease = Math.max(5, leaseSeconds);

        List<CandidateJob> candidates = jdbcTemplate.query("""
                SELECT id, collection_id, document_id, document_revision, content_hash,
                       extractor_version, attempt_count, max_attempts, version
                FROM rag_kg_extraction_job
                WHERE (status = 'QUEUED' AND next_attempt_at <= CURRENT_TIMESTAMP)
                   OR (status = 'RUNNING' AND lease_expires_at <= CURRENT_TIMESTAMP)
                ORDER BY next_attempt_at ASC, created_at ASC
                LIMIT ?
                """,
                (rs, rowNum) -> new CandidateJob(
                        rs.getObject("id", UUID.class),
                        rs.getLong("collection_id"),
                        rs.getLong("document_id"),
                        rs.getLong("document_revision"),
                        rs.getString("content_hash"),
                        rs.getString("extractor_version"),
                        rs.getInt("attempt_count"),
                        rs.getInt("max_attempts"),
                        rs.getLong("version")),
                effectiveBatch);

        List<ClaimedJob> claimed = new ArrayList<>();
        for (CandidateJob candidate : candidates) {
            int updated = jdbcTemplate.update("""
                    UPDATE rag_kg_extraction_job
                    SET status = 'RUNNING',
                        lease_owner = ?,
                        lease_expires_at = CURRENT_TIMESTAMP + (? * INTERVAL '1 second'),
                        attempt_count = attempt_count + 1,
                        version = version + 1,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                      AND version = ?
                      AND (
                          (status = 'QUEUED' AND next_attempt_at <= CURRENT_TIMESTAMP)
                          OR (status = 'RUNNING' AND lease_expires_at <= CURRENT_TIMESTAMP)
                      )
                    """, leaseOwner, effectiveLease, candidate.id(), candidate.version());
            if (updated == 1) {
                claimed.add(new ClaimedJob(
                        candidate.id(),
                        candidate.collectionId(),
                        candidate.documentId(),
                        candidate.documentRevision(),
                        candidate.contentHash(),
                        candidate.extractorVersion(),
                        candidate.attemptCount() + 1,
                        candidate.maxAttempts(),
                        candidate.version() + 1));
            }
        }
        return claimed;
    }

    @Transactional
    public boolean markSucceeded(UUID jobId, long expectedVersion) {
        int updated = jdbcTemplate.update("""
                UPDATE rag_kg_extraction_job
                SET status = 'SUCCEEDED',
                    lease_owner = NULL,
                    lease_expires_at = NULL,
                    last_error = NULL,
                    version = version + 1,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                  AND version = ?
                  AND status = 'RUNNING'
                """, jobId, expectedVersion);
        return updated == 1;
    }

    @Transactional
    public boolean markFailedOrRetry(
            UUID jobId,
            long expectedVersion,
            int currentAttempt,
            int maxAttempts,
            String errorMessage) {
        boolean terminal = currentAttempt >= maxAttempts;
        String nextStatus = terminal ? "FAILED" : "QUEUED";
        long backoffSeconds = terminal ? 0L : Math.min(300L, 5L * (1L << Math.min(currentAttempt, 6)));
        int updated = jdbcTemplate.update("""
                UPDATE rag_kg_extraction_job
                SET status = ?,
                    lease_owner = NULL,
                    lease_expires_at = NULL,
                    next_attempt_at = CURRENT_TIMESTAMP + (? * INTERVAL '1 second'),
                    last_error = ?,
                    version = version + 1,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                  AND version = ?
                  AND status = 'RUNNING'
                """, nextStatus, backoffSeconds, errorMessage, jobId, expectedVersion);
        return updated == 1;
    }

    private static String currentTenantId() {
        String t = TenantSql.currentTenantId();
        return (t == null || t.isBlank()) ? "default" : t;
    }

    private record CandidateJob(
            UUID id,
            long collectionId,
            long documentId,
            long documentRevision,
            String contentHash,
            String extractorVersion,
            int attemptCount,
            int maxAttempts,
            long version) {
    }

    public record ClaimedJob(
            UUID id,
            long collectionId,
            long documentId,
            long documentRevision,
            String contentHash,
            String extractorVersion,
            int attemptCount,
            int maxAttempts,
            long version) {
    }
}
