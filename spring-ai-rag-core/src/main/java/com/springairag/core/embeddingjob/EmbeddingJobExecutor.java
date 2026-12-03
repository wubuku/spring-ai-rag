package com.springairag.core.embeddingjob;

import com.springairag.api.dto.EmbedProgressEvent;
import com.springairag.api.enums.DocumentProcessingStageName;
import com.springairag.api.enums.DocumentProcessingStageStatus;
import com.springairag.core.config.EmbeddingProfileProvider;
import com.springairag.core.properties.RagEmbeddingJobProperties;
import com.springairag.core.config.RagProperties;
import com.springairag.core.documentprocessing.DocumentProcessingRunRepository;
import com.springairag.core.documentprocessing.DocumentProcessingRunService;
import com.springairag.core.logging.SensitiveDataMaskingConverter;
import com.springairag.core.metrics.RagMetricsService;
import com.springairag.core.resilience.UpstreamFailureClassifier;
import com.springairag.core.service.DocumentEmbedService;
import com.springairag.core.service.EmbeddingCommitGuard;
import com.springairag.core.service.EmbeddingCommitRejectedException;
import com.springairag.core.exception.DocumentNotFoundException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Worker 和同步等待请求共用的持久化 embedding job 执行器。
 */
@Service
public class EmbeddingJobExecutor {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingJobExecutor.class);

    private static final int MAX_ERROR_LENGTH = 500;

    private final EmbeddingJobRepository repository;
    private final DocumentEmbedService documentEmbedService;
    private final EmbeddingProfileProvider profileProvider;
    private final RagEmbeddingJobProperties properties;
    private DocumentProcessingRunRepository processingRepository; // optional-claim: 兼容不装配 V61 账本的旧测试构造路径
    private DocumentProcessingRunService processingRunService; // optional-claim: 兼容不装配 V61 账本的旧测试构造路径
    private RagMetricsService metricsService; // optional-claim: 旧测试直接构造执行器时没有指标组件
    private final ScheduledExecutorService heartbeats =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "embedding-job-heartbeat");
                thread.setDaemon(true);
                return thread;
            });

    public EmbeddingJobExecutor(
            EmbeddingJobRepository repository,
            DocumentEmbedService documentEmbedService,
            EmbeddingProfileProvider profileProvider,
            RagProperties properties) {
        this.repository = repository;
        this.documentEmbedService = documentEmbedService;
        this.profileProvider = profileProvider;
        this.properties = properties.getEmbeddingJobs();
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setProcessingRepository(
            DocumentProcessingRunRepository processingRepository) {
        this.processingRepository = processingRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setProcessingRunService(
            DocumentProcessingRunService processingRunService) {
        this.processingRunService = processingRunService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMetricsService(RagMetricsService metricsService) {
        this.metricsService = metricsService;
    }

    public EmbeddingJob executeNow(UUID jobId) {
        String leaseOwner = "sync-" + UUID.randomUUID().toString().replace("-", "");
        return repository.claimById(
                        jobId, leaseOwner, properties.getLeaseSeconds())
                .map(job -> {
                    processClaimed(job, leaseOwner);
                    return repository.find(jobId).orElse(job);
                })
                .orElseGet(() -> repository.find(jobId)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "Embedding job not found: " + jobId)));
    }

    public void processClaimed(EmbeddingJob job, String leaseOwner) {
        ensureProcessingRun(job);
        if (processingRepository != null) {
            processingRepository.mirrorClaimed(job, leaseOwner);
        }
        repository.markProgress(job.id(), leaseOwner, "CLAIMED");
        int heartbeatSeconds = Math.max(10, properties.getLeaseSeconds() / 3);
        ScheduledFuture<?> heartbeat = heartbeats.scheduleAtFixedRate(
                () -> {
                    repository.heartbeat(
                            job.id(), leaseOwner, properties.getLeaseSeconds());
                    if (processingRepository != null) {
                        processingRepository.heartbeat(job, leaseOwner);
                    }
                },
                heartbeatSeconds,
                heartbeatSeconds,
                        TimeUnit.SECONDS);
        try (var background = com.springairag.core.admission.BackgroundWorkScope.open()) {
            long jobProfileId = profileProvider
                    .findRequiredById(job.embeddingProfileId()).id();
            if (!repository.isCommitAllowed(job.id(), leaseOwner, jobProfileId)) {
                terminalWithoutCommit(
                        job, leaseOwner, "Embedding job snapshot is stale");
                return;
            }

            boolean force = repository.find(job.id())
                    .map(EmbeddingJob::force)
                    .orElse(job.force());
            repository.markProgress(job.id(), leaseOwner, "EMBEDDING");
            markStage(job, leaseOwner, DocumentProcessingStageName.PARSING,
                    DocumentProcessingStageStatus.RUNNING, null, null);
            Map<String, Object> result = embed(job, force, leaseOwner);
            repository.markProgress(job.id(), leaseOwner, "COMMITTING");
            finishAttempt(job, force, result, leaseOwner);
        } catch (EmbeddingCommitRejectedException e) {
            terminalWithoutCommit(job, leaseOwner, e.getMessage());
        } catch (RuntimeException e) {
            String error = safeError(e.getMessage());
            boolean nonRetryable = isNonRetryableException(e);
            recordFailedAttempt(job, e, error, null);
            if (e instanceof com.springairag.documents.chunk.ChunkingException chunkingError) {
                markStage(job, leaseOwner, DocumentProcessingStageName.PARSING,
                        DocumentProcessingStageStatus.SUCCEEDED, null, null);
                markStage(job, leaseOwner, DocumentProcessingStageName.CHUNKING,
                        DocumentProcessingStageStatus.FAILED, chunkingError.getCode(), error);
            } else {
                markCurrentStageFailed(job, leaseOwner,
                        nonRetryable ? "NON_RETRYABLE" : "EMBEDDING_FAILED", error);
            }
            if (isDocumentSnapshotSuperseded(error)
                    && trySucceedSupersededSnapshot(job, false, leaseOwner)) {
                return;
            }
            if (isDocumentSnapshotSuperseded(error)) {
                // 文档在 provider 调用期间发生了 revision/派生代际变化：
                // 这不是“不可重试的业务输入错误”，而是旧快照已被新快照取代。
                // 标记为 STALE 并刷新状态行；后续 revision 的 enqueue 会创建
                // 新 generation/job，不能让旧 job 的 FAILED 覆盖当前状态。
                repository.markStale(job.id(), leaseOwner, error);
            } else if (nonRetryable) {
                repository.markNonRetryableFailure(job.id(), leaseOwner, error);
            } else {
                repository.markFailure(
                        job.id(), leaseOwner, error,
                        properties.getRetryBackoffSeconds());
            }
            repository.refreshStateFromJob(job.id());
            mirrorCurrentJob(job.id());
        } finally {
            heartbeat.cancel(true);
        }
    }

    private Map<String, Object> embed(
            EmbeddingJob job,
            boolean force,
            String leaseOwner) {
        EmbeddingCommitGuard guard = () -> {
            long currentProfileId = profileProvider
                    .findRequiredById(job.embeddingProfileId()).id();
            if (!repository.claimCommitAllowed(
                    job.id(), leaseOwner, currentProfileId,
                    properties.getLeaseSeconds())) {
                throw new EmbeddingCommitRejectedException(
                        "Embedding job lost commit eligibility");
            }
        };
        if (processingRepository == null && processingRunService == null) {
            return documentEmbedService.embedDocumentForJob(
                    job.documentId(), force, job.embeddingProfileId(), guard, null);
        }
        return documentEmbedService.embedDocumentForJob(
                job.documentId(), force, job.embeddingProfileId(), guard,
                event -> onProgress(job, leaseOwner, event));
    }

    private void finishAttempt(
            EmbeddingJob job,
            boolean force,
            Map<String, Object> result,
            String leaseOwner) {
        String status = String.valueOf(result.getOrDefault("status", "FAILED"));
        if ("COMPLETED".equals(status)) {
            markStage(job, leaseOwner, DocumentProcessingStageName.FINALIZING,
                    DocumentProcessingStageStatus.SUCCEEDED, null, null);
            if (repository.markSucceeded(job.id(), leaseOwner, true) == 0) {
                terminalWithoutCommit(
                        job, leaseOwner,
                        "Embedding job lost completion eligibility");
            } else {
                repository.refreshStateFromJob(job.id());
                mirrorCurrentJob(job.id());
            }
            return;
        }
        if ("CACHED".equals(status)) {
            markStage(job, leaseOwner, DocumentProcessingStageName.FINALIZING,
                    DocumentProcessingStageStatus.SUCCEEDED, null, null);
            if (repository.markSucceeded(job.id(), leaseOwner, force) > 0) {
                repository.refreshStateFromJob(job.id());
                mirrorCurrentJob(job.id());
                return;
            }
            EmbeddingJob current = repository.find(job.id()).orElse(job);
            long activeProfileId = profileProvider
                    .findRequiredById(job.embeddingProfileId()).id();
            if (!force
                    && current.force()
                    && repository.isCommitAllowed(
                    job.id(), leaseOwner, activeProfileId)) {
                finishAttempt(
                        job, true, embed(job, true, leaseOwner), leaseOwner);
                return;
            }
            terminalWithoutCommit(
                    job, leaseOwner,
                    "Embedding job lost completion eligibility");
            return;
        }
        String error = safeError(String.valueOf(result.getOrDefault(
                "error", "Embedding provider failed")));
        boolean nonRetryable = isNonRetryableResult(error);
        Object details = result.get("failureDetails");
        recordFailedAttempt(job, null, error,
                details instanceof com.springairag.api.dto.FailureDetails failureDetails
                        ? failureDetails : null);
        markCurrentStageFailed(job, leaseOwner,
                nonRetryable ? "NON_RETRYABLE" : "EMBEDDING_FAILED", error);
        if (nonRetryable) {
            repository.markNonRetryableFailure(job.id(), leaseOwner, error);
        } else {
            repository.markFailure(
                    job.id(), leaseOwner, error,
                    properties.getRetryBackoffSeconds());
        }
        repository.refreshStateFromJob(job.id());
        mirrorCurrentJob(job.id());
    }

    private void terminalWithoutCommit(
            EmbeddingJob job,
            String leaseOwner,
            String staleReason) {
        boolean processingLedgerEnabled = processingRepository != null
                || processingRunService != null;
        if (!processingLedgerEnabled) {
            if (repository.isCancellationRequested(job.id())) {
                repository.markCancelled(job.id(), leaseOwner);
            } else {
                repository.markStale(
                        job.id(), leaseOwner, safeError(staleReason));
            }
            repository.refreshStateFromJob(job.id());
            mirrorCurrentJob(job.id());
            return;
        }

        if (!repository.isLeaseOwnedAndLive(job.id(), leaseOwner)) {
            // 仅丢失 lease/owner 不属于 stale；让既有 reclaim 路径接管。
            return;
        }
        if (!repository.isCurrentActiveJob(job.id())) {
            repository.markStale(
                    job.id(), leaseOwner, safeError(staleReason));
        } else if (repository.isCancellationRequested(job.id())) {
            repository.markCancelled(job.id(), leaseOwner);
        } else {
            // 当前 generation 仍 active，但快照/profile/chunker 已不再可提交。
            repository.markStale(
                    job.id(), leaseOwner, safeError(staleReason));
        }
        repository.refreshStateFromJob(job.id());
        mirrorCurrentJob(job.id());
    }

    private void ensureProcessingRun(EmbeddingJob job) {
        if (processingRunService != null) {
            processingRunService.ensureForJob(job, job.origin(), null, true);
        }
    }

    private void onProgress(
            EmbeddingJob job,
            String leaseOwner,
            EmbedProgressEvent event) {
        DocumentProcessingStageName stage = switch (event.phase()) {
            case "PREPARING" -> DocumentProcessingStageName.PARSING;
            case "CHUNKING" -> DocumentProcessingStageName.CHUNKING;
            case "EMBEDDING" -> DocumentProcessingStageName.EMBEDDING;
            case "STORING" -> DocumentProcessingStageName.INDEXING;
            case "COMPLETED" -> DocumentProcessingStageName.FINALIZING;
            default -> null;
        };
        if (stage == null) {
            return;
        }
        if ("CHUNKING".equals(event.phase())) {
            markStage(job, leaseOwner, DocumentProcessingStageName.PARSING,
                    DocumentProcessingStageStatus.SUCCEEDED, null, null);
        } else if ("EMBEDDING".equals(event.phase())) {
            markStage(job, leaseOwner, DocumentProcessingStageName.CHUNKING,
                    DocumentProcessingStageStatus.SUCCEEDED, null, null);
        } else if ("STORING".equals(event.phase())) {
            markStage(job, leaseOwner, DocumentProcessingStageName.EMBEDDING,
                    DocumentProcessingStageStatus.SUCCEEDED, null, null);
        } else if ("COMPLETED".equals(event.phase())) {
            markStage(job, leaseOwner, DocumentProcessingStageName.INDEXING,
                    DocumentProcessingStageStatus.SUCCEEDED, null, null);
            markStage(job, leaseOwner, DocumentProcessingStageName.FINALIZING,
                    DocumentProcessingStageStatus.RUNNING, null, null);
        }
        markStage(job, leaseOwner, stage,
                DocumentProcessingStageStatus.RUNNING, null, null);
        if (processingRepository != null) {
            processingRepository.updateStageProgress(
                    job, leaseOwner, stage, event.current(), event.total(),
                    event.phase());
        }
    }

    private void markStage(
            EmbeddingJob job,
            String leaseOwner,
            DocumentProcessingStageName stage,
            DocumentProcessingStageStatus status,
            String errorCode,
            String error) {
        if (processingRepository != null) {
            processingRepository.markStage(
                    job, leaseOwner, stage, status, errorCode, error);
        }
    }

    private void markCurrentStageFailed(
            EmbeddingJob job,
            String leaseOwner,
            String errorCode,
            String error) {
        if (processingRepository != null) {
            processingRepository.markCurrentStageFailed(
                    job, leaseOwner, errorCode, error);
        }
    }

    /**
     * 记录一次失败尝试，让"job 静默重试"在日志和指标里可见。
     *
     * <p>此前的失败分支只写 DB 的 last_error，没有结构化日志也没有指标：
     * 一个坏 provider 会在 {@code retry-backoff-seconds} 的节奏上反复调用，
     * 运维只能靠翻 job 表猜原因。
     */
    private void recordFailedAttempt(EmbeddingJob job, Throwable error, String errorMessage,
                                     com.springairag.api.dto.FailureDetails knownDetails) {
        String provider;
        try {
            provider = profileProvider
                    .findRequiredById(job.embeddingProfileId()).provider();
        } catch (RuntimeException profileError) {
            provider = "unknown";
        }
        var details = knownDetails != null
                ? knownDetails
                : error != null
                ? UpstreamFailureClassifier.classify(error)
                : UpstreamFailureClassifier.classify(
                        new IllegalStateException(errorMessage));
        if (metricsService != null) {
            metricsService.recordUpstreamFailure("embedding.job", provider, details);
        }
        log.warn("Embedding job attempt failed operation=embedding.job provider={} "
                        + "jobId={} documentId={} profileId={} attempt={} reason={} retryable={} error={}",
                provider, job.id(), job.documentId(), job.embeddingProfileId(),
                job.attemptCount(), details.reason(), details.retryable(), errorMessage);
    }

    private boolean isNonRetryableException(RuntimeException error) {
        return error instanceof DocumentNotFoundException
                || error instanceof IllegalArgumentException;
    }

    private boolean isNonRetryableResult(String error) {
        if (error == null || error.isBlank()) {
            return false;
        }
        String normalized = error.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("document content is empty")
                || normalized.contains("produced no chunks")
                || normalized.contains("result count mismatch")
                || normalized.contains("response order mismatch")
                || normalized.contains("embedding is null")
                || normalized.contains("dimension mismatch")
                || normalized.contains("non-finite value")
                || normalized.contains("unsupported document")
                || normalized.contains("unsupported chunker");
    }

    /**
     * 文档版本/本地索引代际 CAS 失败表示“本次 provider 结果对应旧快照”，
     * 与 provider 或输入本身的永久失败不同。这样的 job 必须收敛为 STALE，
     * 否则其状态行会挡住同一文档后续 revision 的重新入队。
     */
    static boolean isDocumentSnapshotSuperseded(String error) {
        if (error == null || error.isBlank()) {
            return false;
        }
        String normalized = error.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("document changed while embeddings")
                || normalized.contains("document changed during embedding")
                || normalized.contains("document changed while allocating local index")
                || normalized.contains("document changed while preparing local keyword index");
    }

    /**
     * 旧文档快照的 job 已被同内容新 revision 取代时，尝试把本次结果落为
     * CACHED 而不是把状态写成失败。这样 provider 结果仍可复用，且不会在
     * create→update→tombstone→restore 的合法生命周期中留下永久 FAILED。
     */
    private boolean trySucceedSupersededSnapshot(
            EmbeddingJob job, boolean force, String leaseOwner) {
        long currentProfileId = profileProvider
                .findRequiredById(job.embeddingProfileId()).id();
        if (!repository.isCommitAllowed(job.id(), leaseOwner, currentProfileId)) {
            return false;
        }
        if (repository.markSucceeded(job.id(), leaseOwner, force) == 0) {
            return false;
        }
        repository.refreshStateFromJob(job.id());
        mirrorCurrentJob(job.id());
        return true;
    }

    private void mirrorCurrentJob(UUID jobId) {
        if (processingRepository != null) {
            repository.find(jobId).ifPresent(processingRepository::mirrorJob);
        }
    }

    private String safeError(String value) {
        String raw = value == null || value.isBlank()
                ? "Embedding job failed"
                : value;
        String masked = SensitiveDataMaskingConverter.maskSensitiveData(raw);
        return masked.length() <= MAX_ERROR_LENGTH
                ? masked
                : masked.substring(0, MAX_ERROR_LENGTH);
    }

    @PreDestroy
    public void shutdown() {
        heartbeats.shutdownNow();
    }
}
