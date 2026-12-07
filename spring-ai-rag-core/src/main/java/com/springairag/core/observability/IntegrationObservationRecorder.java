package com.springairag.core.observability;

import com.springairag.core.config.RagProperties;
import com.springairag.core.tenant.TenantContext;
import com.springairag.core.tenant.TenantScopedJob;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.LongAdder;

/**
 * 有界、异步、fail-open 的 HTTP 观测记录器。
 *
 * <p>在 {@link #record(IntegrationObservation)} 入口捕获调用线程的 {@link TenantContext} 快照，
 * 并在 {@link #flush()} 时按租户分组显式恢复上下文，确保多租户 STRICT 模式下不会跨租户串写或
 * 因停机/定时刷盘无上下文触发 RLS WITH CHECK 违例。</p>
 */
@Component
@TenantScopedJob
public final class IntegrationObservationRecorder {

    private static final Logger log =
            LoggerFactory.getLogger(IntegrationObservationRecorder.class);

    private static final String UNBOUND_TENANT_KEY = "__unbound__";

    private record QueuedObservation(
            TenantContext tenantContext,
            IntegrationObservation observation) {
        String groupKey() {
            return tenantContext == null ? UNBOUND_TENANT_KEY : tenantContext.tenantId();
        }
    }

    private final IntegrationObservationRepository repository;
    private final RagProperties properties;
    private final ArrayBlockingQueue<QueuedObservation> queue;
    private final LongAdder droppedEvents = new LongAdder();
    private final MeterRegistry meterRegistry;

    public IntegrationObservationRecorder(
            IntegrationObservationRepository repository,
            RagProperties properties,
            io.micrometer.core.instrument.MeterRegistry meterRegistry) {
        this.repository = repository;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        int capacity = properties.getIntegrationObservability().getQueueCapacity();
        this.queue = new ArrayBlockingQueue<>(capacity);
        Gauge.builder(
                        "rag.integration.observation.queue.depth",
                        queue,
                        ArrayBlockingQueue::size)
                .description("Current integration observation queue depth")
                .register(meterRegistry);
    }

    public void record(IntegrationObservation observation) {
        if (observation == null
                || !properties.getIntegrationObservability().isEnabled()) {
            return;
        }
        if (!queue.offer(new QueuedObservation(TenantContext.current(), observation))) {
            dropped("queue_full", 1);
        }
    }

    public long droppedEvents() {
        return droppedEvents.sum();
    }

    public int queueDepth() {
        return queue.size();
    }

    @Scheduled(
            fixedDelayString = "${rag.integration-observability.flush-interval:1s}",
            initialDelayString = "${rag.integration-observability.flush-interval:1s}")
    void scheduledFlush() {
        flush();
    }

    /**
     * 同步排空一个有界批次，供定时任务、测试和停机使用。
     * 按捕获的租户分组独立写入，避免不同租户观测混写到同一租户上下文下。
     */
    public int flush() {
        if (!properties.getIntegrationObservability().isEnabled()) {
            return 0;
        }
        int batchSize = properties.getIntegrationObservability().getFlushBatchSize();
        List<QueuedObservation> drained = new ArrayList<>(batchSize);
        queue.drainTo(drained, batchSize);
        if (drained.isEmpty()) {
            return 0;
        }
        Map<String, List<QueuedObservation>> grouped = new LinkedHashMap<>();
        for (QueuedObservation item : drained) {
            grouped.computeIfAbsent(item.groupKey(), ignored -> new ArrayList<>()).add(item);
        }
        int timeoutMs = Math.max(
                100,
                Math.min(10_000, properties.getUsage().getRecordTimeoutMs()));
        int flushed = 0;
        for (List<QueuedObservation> group : grouped.values()) {
            TenantContext snapshot = group.get(0).tenantContext();
            List<IntegrationObservation> observations = group.stream()
                    .map(QueuedObservation::observation)
                    .toList();
            TenantContext previous = TenantContext.current();
            if (snapshot != null) {
                TenantContext.set(snapshot);
            }
            try {
                repository.upsert(observations, timeoutMs);
                recordFlushMetric("success");
                flushed += observations.size();
            } catch (RuntimeException failure) {
                dropped("repository_failure", observations.size());
                recordFlushMetric("failure");
                log.warn(
                        "Integration observation batch dropped: size={}, reason={}",
                        observations.size(),
                        failure.getClass().getSimpleName());
            } finally {
                if (snapshot != null) {
                    if (previous == null) {
                        TenantContext.clear();
                    } else {
                        TenantContext.set(previous);
                    }
                }
            }
        }
        return flushed;
    }

    @Scheduled(
            fixedDelayString = "${rag.integration-observability.cleanup-interval:1h}",
            initialDelayString = "${rag.integration-observability.cleanup-interval:1h}")
    void scheduledCleanup() {
        if (properties.getDataGovernance().isCentralCleanupEnabled()) {
            return;
        }
        cleanupExpiredNow();
    }

    /** 供统一数据治理协调器调用。 */
    public void cleanupExpiredNow() {
        if (!properties.getIntegrationObservability().isEnabled()) {
            return;
        }
        try {
            repository.deleteExpired(
                    java.time.Instant.now().minus(
                            properties.getIntegrationObservability().getRetention()),
                    properties.getIntegrationObservability().getCleanupBatchSize(),
                    Math.max(
                            100,
                            Math.min(
                                    10_000,
                                    properties.getUsage().getRecordTimeoutMs())));
            recordCleanupMetric("success");
        } catch (RuntimeException failure) {
            recordCleanupMetric("failure");
            log.warn("Integration observation cleanup failed: reason=repository_failure");
        }
    }

    @PreDestroy
    void shutdown() {
        Duration timeout =
                properties.getIntegrationObservability().getShutdownDrainTimeout();
        long deadline = System.nanoTime()
                + Math.max(0, timeout.toNanos());
        while (!queue.isEmpty() && System.nanoTime() < deadline) {
            int before = queue.size();
            flush();
            if (queue.size() >= before) {
                break;
            }
        }
        if (!queue.isEmpty()) {
            dropped("shutdown_timeout", queue.size());
            queue.clear();
        }
    }

    private void dropped(String reason, int count) {
        if (count <= 0) {
            return;
        }
        droppedEvents.add(count);
        Counter.builder("rag.integration.observation.dropped")
                .description("Integration observations dropped before durable rollup")
                .tag("reason", reason)
                .register(meterRegistry)
                .increment(count);
    }

    private void recordFlushMetric(String result) {
        Counter.builder("rag.integration.observation.flush")
                .description("Integration observation flush attempts")
                .tag("result", result)
                .register(meterRegistry)
                .increment();
    }

    private void recordCleanupMetric(String result) {
        Counter.builder("rag.integration.observation.cleanup")
                .description("Expired integration observation cleanup attempts")
                .tag("result", result)
                .register(meterRegistry)
                .increment();
    }
}
