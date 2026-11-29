package com.springairag.core.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.springairag.core.tenant.TenantContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Performance Optimization Configuration
 *
 * <p>Provides:
 * <ul>
 *   <li>Caching EmbeddingModel — wraps the original EmbeddingModel, caches vectors for identical text</li>
 *   <li>Retrieval-dedicated thread pool — for HybridRetrieverService parallel vector/full-text retrieval</li>
 * </ul>
 */
@Configuration
public class PerformanceConfig {
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.springairag.core.admission.DependencyCallExecutor dependencyExecutor;

    /**
     * RAG advisor 专用线程池（知识模式多查询并行检索）。
     *
     * <p>Spring AI 的 {@code RetrievalAugmentationAdvisor} 在未注入
     * {@code TaskExecutor} 时，会为每个 advisor 实例新建一个 core=4 / max=16
     * 的 {@code ThreadPoolTaskExecutor} 且从不 shutdown。本仓每次 chat attempt
     * 都会重新构建 advisor，如果沿用默认实现，线程数会随请求量线性增长
     * （12 分钟 soak 实测 153 → 725）。这里提供一个共享的有界池：并行度保留，
     * 但线程总量封顶，队列满时回退到调用线程执行（CallerRuns），不拒绝请求。
     */
    @Bean("ragAdvisorExecutor")
    public TaskExecutor ragAdvisorExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(256);
        executor.setThreadNamePrefix("rag-advisor-");
        ContextPropagatingTaskDecorator requestContext =
                new ContextPropagatingTaskDecorator();
        executor.setTaskDecorator(task -> com.springairag.core.logging.MdcContext.wrap(
                requestContext.decorate(task)));
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }

    /**
     * Retrieval-dedicated thread pool
     *
     * <p>Fixed 4 threads, used for HybridRetrieverService CompletableFuture parallel retrieval.
     * Does not use the default ForkJoinPool to avoid competing with other async tasks.
     */
    @Bean("ragSearchExecutor")
    public ExecutorService ragSearchExecutor() {
        return new ThreadPoolExecutor(
                4, 4, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(r, "rag-search");
                    t.setDaemon(true);
                    return t;
                },
                (task, executor) -> {
                    throw new com.springairag.core.admission.AdmissionRejectedException();
                }) {
            @Override
            public void execute(Runnable command) {
                // Hybrid retrieval opens RLS-protected connections on these
                // workers. Carry the submitting request's tenant snapshot so
                // TenantGucDataSource can bind app.current_tenant_id.
                super.execute(TenantContext.wrap(command));
            }
        };
    }

    /**
     * EACH_COLLECTION 专用 embedding 池，避免慢模型占用检索 worker。
     */
    @Bean("ragEmbeddingExecutor")
    public ExecutorService ragEmbeddingExecutor() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                4,
                4,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(32),
                r -> {
                    Thread thread = new Thread(r, "rag-embedding");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        return pool;
    }

    /**
     * Model comparison dedicated thread pool
     *
     * <p>Core 2 threads, max 8 threads, supports dynamic expansion for model comparison scenarios.
     * Reuses threads to avoid creating a new ExecutorService for each comparison (resource leak).
     */
    @Bean("modelComparisonExecutor")
    public ExecutorService modelComparisonExecutor() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                2, 8, 60L, TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(16),
                r -> {
                    Thread t = new Thread(r, "model-compare");
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /**
     * Caching EmbeddingModel — wraps the original EmbeddingModel
     *
     * <p>Caches Caffeine results for embed(text) calls; the same text won't call the API again within the TTL.
     * Marked @Primary so it is injected by preference, giving HybridRetrieverService etc. automatic caching.
     */
    @Bean
    @Primary
    public EmbeddingModel cachedEmbeddingModel(
            @Qualifier("embeddingModel") EmbeddingModel delegate,
            @Qualifier("embeddingCacheManager") CacheManager embeddingCacheManager,
            MeterRegistry meterRegistry) {

        EmbeddingModel governed = dependencyExecutor == null ? delegate
                : new com.springairag.core.admission.GovernedEmbeddingModel(delegate, dependencyExecutor);
        return new CachingEmbeddingModel(governed, embeddingCacheManager, meterRegistry);
    }

    /**
     * Cached wrapper for EmbeddingModel — with Micrometer cache hit rate tracking
     */
    static class CachingEmbeddingModel implements EmbeddingModel {

        private final EmbeddingModel delegate;
        private final Cache cache;
        private final Counter hitCounter;
        private final Counter missCounter;
        private final AtomicLong cacheSize;

        CachingEmbeddingModel(EmbeddingModel delegate, CacheManager cacheManager,
                              MeterRegistry meterRegistry) {
            this.delegate = delegate;
            this.cache = cacheManager.getCache("embeddings");
            this.hitCounter = Counter.builder("rag.cache.embedding.hit")
                    .description("Embedding cache hit count")
                    .register(meterRegistry);
            this.missCounter = Counter.builder("rag.cache.embedding.miss")
                    .description("Embedding cache miss count")
                    .register(meterRegistry);
            this.cacheSize = new AtomicLong(0);
            meterRegistry.gauge("rag.cache.embedding.size", cacheSize);
        }

        @Override
        public float[] embed(String text) {
            Float[] cached = cache.get(text, Float[].class);
            if (cached != null) {
                hitCounter.increment();
                float[] result = new float[cached.length];
                for (int i = 0; i < cached.length; i++) {
                    result[i] = cached[i];
                }
                return result;
            }

            missCounter.increment();
            float[] vector = delegate.embed(text);
            Float[] boxed = new Float[vector.length];
            for (int i = 0; i < vector.length; i++) {
                boxed[i] = vector[i];
            }
            cache.put(text, boxed);
            cacheSize.incrementAndGet();
            return vector;
        }

        @Override
        public float[] embed(Document document) {
            return embed(document.getText());
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            return delegate.call(request);
        }

        @Override
        public int dimensions() {
            return delegate.dimensions();
        }
    }
}
