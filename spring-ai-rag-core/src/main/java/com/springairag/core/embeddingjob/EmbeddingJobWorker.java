package com.springairag.core.embeddingjob;

import com.springairag.core.properties.RagEmbeddingJobProperties;
import com.springairag.core.config.RagProperties;
import com.springairag.core.config.EmbeddingProfileProvider;
import com.springairag.core.service.DocumentEmbedService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import jakarta.annotation.PostConstruct;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import com.springairag.core.tenant.TenantContext;
import com.springairag.core.tenant.TenantScopedJob;
import com.springairag.core.tenant.TenantWorkItemAssert;

/**
 * 事件唤醒、低频扫描兜底、租约化的有界 embedding job worker。
 */
@Component
@ConditionalOnProperty(
        prefix = "rag.embedding-jobs",
        name = "enabled",
        havingValue = "true",
        // 新能力默认启用：外部应用常以自己的 application.yml 遮蔽 core jar
        // 内的同名配置，属性缺失时若按 false 处理，异步摄入会静默停在 QUEUED。
        matchIfMissing = true)
@TenantScopedJob
public class EmbeddingJobWorker {

    private static final Logger log =
            LoggerFactory.getLogger(EmbeddingJobWorker.class);
    private final EmbeddingJobRepository repository;
    private final EmbeddingJobExecutor executor;
    private final RagEmbeddingJobProperties properties;
    private final String workerId = "embed-" + UUID.randomUUID()
            .toString().replace("-", "").substring(0, 16);
    private final Semaphore slots;
    private final ExecutorService workers;
    private final AtomicBoolean wakeRequested = new AtomicBoolean();
    private final AtomicBoolean dispatchScheduled = new AtomicBoolean();
    private final AtomicBoolean shuttingDown = new AtomicBoolean();

    @Autowired
    public EmbeddingJobWorker(
            EmbeddingJobRepository repository,
            EmbeddingJobExecutor executor,
            RagProperties properties) {
        this.repository = repository;
        this.executor = executor;
        this.properties = properties.getEmbeddingJobs();
        int concurrency = this.properties.getWorkerConcurrency();
        this.slots = new Semaphore(concurrency);
        this.workers = Executors.newFixedThreadPool(concurrency, r -> {
            Thread thread = new Thread(r, "embedding-job-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    public EmbeddingJobWorker(
            EmbeddingJobRepository repository,
            DocumentEmbedService documentEmbedService,
            EmbeddingProfileProvider profileProvider,
            RagProperties properties) {
        this(repository, new EmbeddingJobExecutor(
                repository, documentEmbedService, profileProvider, properties),
                properties);
    }

    /**
     * 启动后立即恢复上一次进程遗留的 QUEUED/RUNNING 到期任务。
     *
     * <p>重启后没有事务提交事件；若只依赖下一次定时扫描，短暂运行或
     * 就绪探针场景会把可恢复任务留在队列里。这里与事件入口共用合并调度，
     * 数据库不可用时由 dispatchLoop 记录警告并等待下一次恢复扫描。</p>
     */
    @PostConstruct
    void resumeQueuedJobsOnStartup() {
        wakeUp();
    }

    @Scheduled(
            fixedDelayString = "${rag.embedding-jobs.poll-interval-ms:30000}")
    public void poll() {
        wakeUp();
    }

    @EventListener
    public void onJobsAvailable(EmbeddingJobsAvailableEvent event) {
        wakeUp();
    }

    /**
     * 合并并异步执行唤醒，不在提交事务线程中查询数据库或调用模型。
     */
    public void wakeUp() {
        if (shuttingDown.get()) {
            return;
        }
        wakeRequested.set(true);
        scheduleDispatch();
    }

    private void scheduleDispatch() {
        if (!dispatchScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            workers.submit(TenantContext.wrap(this::dispatchLoop));
        } catch (RejectedExecutionException e) {
            dispatchScheduled.set(false);
            if (!shuttingDown.get()) {
                log.warn("Embedding job wake-up was rejected; "
                        + "the recovery scan will retry", e);
            }
        }
    }

    private void dispatchLoop() {
        try {
            do {
                wakeRequested.set(false);
                dispatchAvailableJobs();
            } while (wakeRequested.get() && !shuttingDown.get());
        } catch (RuntimeException e) {
            log.warn("Embedding job wake-up failed; "
                    + "the recovery scan will retry", e);
        } finally {
            dispatchScheduled.set(false);
            if (wakeRequested.get() && !shuttingDown.get()) {
                scheduleDispatch();
            }
        }
    }

    private void dispatchAvailableJobs() {
        int claimLimit = Math.min(
                properties.getClaimBatchSize(), slots.availablePermits());
        for (int i = 0; i < claimLimit; i++) {
            if (!slots.tryAcquire()) {
                break;
            }
            String leaseOwner = nextLeaseOwner();
            java.util.List<EmbeddingJob> claimed;
            try {
                claimed = repository.claim(
                        leaseOwner, 1, properties.getLeaseSeconds());
            } catch (RuntimeException e) {
                slots.release();
                throw e;
            }
            if (claimed.isEmpty()) {
                slots.release();
                break;
            }
            EmbeddingJob job = claimed.getFirst();
            try {
                // WP8：dispatchLoop 已在逐租户 scope 内；内层任务必须显式携带快照，
                // 且执行前断言 claim 行 tenant 与 scope 一致（防「合法但错 GUC」串台）。
                workers.submit(TenantContext.wrap(() -> {
                    try {
                        TenantWorkItemAssert.assertMatchesScope(
                                job.tenantId(), "embedding job " + job.id());
                        process(job, leaseOwner);
                    } finally {
                        slots.release();
                        wakeUp();
                    }
                }));
            } catch (RejectedExecutionException e) {
                slots.release();
                if (!shuttingDown.get()) {
                    log.warn("Claimed embedding job could not be submitted; "
                            + "its lease will be recovered", e);
                }
                break;
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        workers.shutdown();
        try {
            if (!workers.awaitTermination(5, TimeUnit.SECONDS)) {
                workers.shutdownNow();
                workers.awaitTermination(1, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            workers.shutdownNow();
        }
        try {
            int requeued = repository.requeueOwnedRunning(workerId);
            if (requeued > 0) {
                log.info("Requeued {} embedding job(s) held by stopping worker {}",
                        requeued, workerId);
            }
        } catch (RuntimeException e) {
            // 租约仍会在过期后由恢复扫描回收；停机本身不应因清理失败而中断。
            log.warn("Failed to requeue embedding jobs held by stopping worker {}",
                    workerId, e);
        }
    }

    void process(EmbeddingJob job) {
        String leaseOwner = job.leaseOwner() == null
                ? nextLeaseOwner()
                : job.leaseOwner();
        process(job, leaseOwner);
    }

    private void process(EmbeddingJob job, String leaseOwner) {
        executor.processClaimed(job, leaseOwner);
    }

    private String nextLeaseOwner() {
        return workerId + "-"
                + UUID.randomUUID().toString().replace("-", "");
    }

}
