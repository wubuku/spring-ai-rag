package com.springairag.core.retrieval;

import com.springairag.api.dto.RetrievalConfig;
import com.springairag.api.dto.RetrievalResult;
import com.springairag.api.enums.CollectionCoverageMode;
import com.springairag.api.enums.ErrorCode;
import com.springairag.core.exception.EmbeddingException;
import com.springairag.core.exception.RagException;
import com.springairag.core.config.EmbeddingProfile;
import com.springairag.core.config.EmbeddingProfileModelResolver;
import com.springairag.core.config.EmbeddingProfileProvider;
import com.springairag.core.config.EmbeddingVectorColumns;
import com.springairag.core.config.RagProperties;
import com.springairag.api.kg.GraphEvidenceRef;
import com.springairag.api.kg.GraphExpansionRequest;
import com.springairag.api.kg.GraphExpansionResult;
import com.springairag.api.kg.GraphRetrievalScope;
import com.springairag.api.kg.GraphStore;
import com.springairag.core.properties.RagKgProperties;
import com.springairag.core.properties.RagRetrievalProperties;
import com.springairag.core.properties.RagRerankProperties;
import com.springairag.core.metrics.RagMetricsService;
import com.springairag.core.retrieval.fulltext.FulltextSearchProvider;
import com.springairag.core.retrieval.fulltext.FulltextSearchProviderFactory;
import com.springairag.core.retrieval.fulltext.NoOpFulltextSearchProvider;
import com.springairag.core.retrieval.fulltext.QueryLang;
import com.springairag.core.service.DocumentDerivationDescriptorProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Hybrid retrieval service.
 *
 * <p>Combines vector search and full-text search, improving recall quality through result fusion.
 * Full-text search strategy is auto-selected by {@link FulltextSearchProviderFactory}:
 * <ul>
 *   <li>Chinese: jieba FTS → pg_trgm → none</li>
 *   <li>English/other: English FTS → pg_trgm → none</li>
 * </ul>
 */
@Service
public class HybridRetrieverService {

    private static final Logger log = LoggerFactory.getLogger(HybridRetrieverService.class);
    private static final int MAX_COVERAGE_IN_FLIGHT_BRANCHES = 80;
    private static final int MAX_COVERAGE_BRANCH_ROWS = 200;
    private static final int MAX_COVERAGE_COLLECTIONS = 20;
    private static final int MAX_COVERAGE_RAW_ROWS = 8_000;
    /** ANN 候选池：先按向量取候选，再在外层做新鲜度过滤，避免 JOIN 让 HNSW 失效。 */
    private static final int VECTOR_CANDIDATE_MULTIPLIER = 10;
    private static final int VECTOR_MIN_CANDIDATES = 100;
    private static final int VECTOR_MAX_CANDIDATES = 1_000;

    private final EmbeddingModel embeddingModel;
    private final EmbeddingProfileProvider profileProvider;
    private EmbeddingProfileModelResolver profileModelResolver;
    private final JdbcTemplate jdbcTemplate;
    private final Executor taskExecutor;
    private volatile Executor embeddingExecutor = ForkJoinPool.commonPool();
    private final Semaphore coverageBranchPermits =
            new Semaphore(MAX_COVERAGE_IN_FLIGHT_BRANCHES);
    private final RagRetrievalProperties retrieval;
    private final RagRerankProperties rerank;
    private final RagKgProperties kgProperties;
    private final FulltextSearchProviderFactory fulltextProviderFactory; // optional-claim: FulltextSearchProviderFactory 是无条件 @Component，null 臂只在不走 Spring 装配的构造路径可达；守卫真正的职责是全文检索的降级形态——拿不到 provider 时退回 NoOpFulltextSearchProvider 而不是让检索失败
    private final RetrievalEmptyReasonProbe emptyReasonProbe; // optional-claim: RetrievalEmptyReasonProbe 是无条件 @Component，null 臂只在不走 Spring 装配的构造路径可达；守卫真正的职责是"融合结果非空就不必探针"——探针只为归因而存在，是额外开销
    private final DocumentDerivationDescriptorProvider descriptorProvider;
    private final int retrievalTimeoutSeconds;
    private volatile GraphStore graphStore;

    /**
     * HNSW 迭代扫描能力探测（可选：纯手工构造的测试实例未注入时不启用）。
     * GUC 设置只在事务内生效，避免污染连接池。
     */
    private HnswIterativeScanSupport hnswSupport;
    private TransactionTemplate hnswGucTransaction;

    /** 可选注入：单元测试直接 new 该服务时不依赖 Micrometer。 */
    private RagMetricsService metricsService; // optional-claim: 兼容按旧构造器手写实例化的单测

    @Autowired(required = false)
    public void setMetricsService(RagMetricsService metricsService) {
        this.metricsService = metricsService;
    }

    @Autowired(required = false)
    void setGraphStoreProvider(ObjectProvider<GraphStore> graphStoreProvider) {
        this.graphStore = graphStoreProvider == null ? null : graphStoreProvider.getIfAvailable();
    }

    public void setGraphStore(GraphStore graphStore) {
        this.graphStore = graphStore;
    }

    @Autowired
    void setHnswIterativeScanSupport(ObjectProvider<HnswIterativeScanSupport> supportProvider) {
        this.hnswSupport = supportProvider.getIfAvailable();
        bindHnswTransactionTemplate();
    }

    @Autowired
    void setHnswTransactionManager(ObjectProvider<PlatformTransactionManager> managerProvider) {
        this.hnswTransactionManager = managerProvider.getIfAvailable();
        bindHnswTransactionTemplate();
    }

    private PlatformTransactionManager hnswTransactionManager;

    private void bindHnswTransactionTemplate() {
        this.hnswGucTransaction = hnswSupport == null || hnswTransactionManager == null
                ? null
                : new TransactionTemplate(hnswTransactionManager);
    }

    /** 测试用注入点：显式绑定能力探测与事务模板，不依赖 Spring 反射注入。 */
    void configureHnswGuc(HnswIterativeScanSupport support, TransactionTemplate transactionTemplate) {
        this.hnswSupport = support;
        this.hnswGucTransaction = transactionTemplate;
    }
    private final int probeTimeoutMs;
    private final com.springairag.core.properties.RagAdmissionProperties admissionProperties;

    private <Result> Supplier<Result> dependencyTask(Supplier<Result> task) {
        int timeout = com.springairag.core.admission.DependencyCallContext.background()
                ? admissionProperties.getBackgroundEmbeddingTimeoutMs() : admissionProperties.getDependencyTimeoutMs();
        return com.springairag.core.admission.DependencyCallContext.capture(task, timeout);
    }

    @Autowired
    public HybridRetrieverService(
            EmbeddingModel embeddingModel,
            EmbeddingProfileProvider profileProvider,
            JdbcTemplate jdbcTemplate,
            RagProperties ragProperties,
            @Autowired(required = false) FulltextSearchProviderFactory fulltextProviderFactory,
            @Autowired(required = false) @org.springframework.beans.factory.annotation.Qualifier("ragSearchExecutor") Executor taskExecutor,
            @Autowired(required = false) RetrievalEmptyReasonProbe emptyReasonProbe) {
        this.embeddingModel = embeddingModel;
        this.admissionProperties = ragProperties.getAdmission();
        this.profileProvider = profileProvider;
        this.jdbcTemplate = jdbcTemplate;
        this.retrieval = ragProperties.getRetrieval();
        this.rerank = ragProperties.getRerank();
        this.kgProperties = ragProperties.getKg();
        this.descriptorProvider =
                new DocumentDerivationDescriptorProvider(ragProperties);
        this.retrievalTimeoutSeconds = ragProperties.getAsync().getRetrievalTimeoutSeconds();
        this.taskExecutor = taskExecutor != null ? taskExecutor : Runnable::run;
        this.fulltextProviderFactory = fulltextProviderFactory;
        this.emptyReasonProbe = emptyReasonProbe;
        this.probeTimeoutMs = ragProperties.getRetrievalDiagnostics().getProbeTimeoutMs();
        log.info("HybridRetrieverService initialized, retrievalTimeout={}s, fulltextStrategy={}",
                retrievalTimeoutSeconds,
                fulltextProviderFactory != null ? "auto-detect" : "disabled (no factory)");
    }

    @Autowired
    void setProfileModelResolver(EmbeddingProfileModelResolver profileModelResolver) {
        this.profileModelResolver = profileModelResolver;
    }

    @Autowired(required = false)
    void setCoverageEmbeddingExecutor(
            @org.springframework.beans.factory.annotation.Qualifier("ragEmbeddingExecutor")
            Executor embeddingExecutor) {
        if (embeddingExecutor != null) {
            this.embeddingExecutor = embeddingExecutor;
        }
    }

    public HybridRetrieverService(
            EmbeddingModel embeddingModel,
            EmbeddingProfileProvider profileProvider,
            JdbcTemplate jdbcTemplate,
            RagProperties ragProperties,
            FulltextSearchProviderFactory fulltextProviderFactory,
            Executor taskExecutor) {
        this(
                embeddingModel,
                profileProvider,
                jdbcTemplate,
                ragProperties,
                fulltextProviderFactory,
                taskExecutor,
                null);
    }

    HybridRetrieverService(
            EmbeddingModel embeddingModel,
            JdbcTemplate jdbcTemplate,
            RagProperties ragProperties,
            FulltextSearchProviderFactory fulltextProviderFactory,
            Executor taskExecutor) {
        this(
                embeddingModel,
                () -> new EmbeddingProfile(
                        1L,
                        "test-embedding-profile",
                        "test",
                        "test-model",
                        "test-revision",
                        1024,
                        "COSINE",
                        "PROVIDER_DEFAULT",
                        true),
                jdbcTemplate,
                ragProperties,
                fulltextProviderFactory,
                taskExecutor,
                null);
    }

    /**
     * Detect query language and select the full-text search strategy.
     */
    private FulltextSearchProvider selectFulltextProvider(String query) {
        if (fulltextProviderFactory == null) {
            return new NoOpFulltextSearchProvider();
        }
        QueryLang lang = fulltextProviderFactory.detectLang(query);
        return fulltextProviderFactory.getProvider(lang);
    }

    /**
     * Determines whether full-text search should be used.
     */
    private boolean isFulltextAvailable(RetrievalConfig config, FulltextSearchProvider provider) {
        if (!retrieval.isFulltextEnabled()) return false;
        if (!provider.isAvailable()) return false;
        return config == null || config.isUseHybridSearch();
    }

    /**
     * Hybrid search entry point.
     */
    public List<RetrievalResult> search(String query, List<Long> documentIds,
                                         List<Long> excludeIds, int limit) {
        return searchInScope(query, RetrievalScope.forDocumentIds(documentIds),
                excludeIds, limit,
                RetrievalConfig.builder()
                        .maxResults(limit)
                        .useRerank(false)
                        .build());
    }

    /**
     * Hybrid search entry point with retrieval config.
     */
    public List<RetrievalResult> search(String query, List<Long> documentIds,
                                         List<Long> excludeIds, int limit,
                                         RetrievalConfig config) {
        return searchInScope(query, RetrievalScope.forDocumentIds(documentIds),
                excludeIds, limit, config);
    }

    public List<RetrievalResult> searchInScope(
            String query, RetrievalScope scope,
            List<Long> excludeIds, int limit) {
        return searchInScope(query, scope, excludeIds, limit,
                RetrievalConfig.builder()
                        .maxResults(limit)
                        .useRerank(false)
                        .build());
    }

    /**
     * 使用授权后的统一范围执行混合检索。
     */
    public List<RetrievalResult> searchInScope(
            String query, RetrievalScope requestedScope,
            List<Long> excludeIds, int limit,
            RetrievalConfig config) {
        return searchInScope(
                query, requestedScope, excludeIds, limit, config, null);
    }

    /**
     * 使用授权范围和可选 JSONB containment 条件执行混合检索。
     */
    public List<RetrievalResult> searchInScope(
            String query, RetrievalScope requestedScope,
            List<Long> excludeIds, int limit,
            RetrievalConfig config,
            JsonbContainmentFilter payloadFilter) {
        return searchInScopeDetailed(
                query, requestedScope, excludeIds, limit, config,
                RetrievalFilters.ofPayload(payloadFilter)).results();
    }

    /**
     * 内部详细检索入口。公开 list API 只取结果列表。
     */
    public RetrievalOutcome searchInScopeDetailed(
            String query,
            RetrievalScope requestedScope,
            List<Long> excludeIds,
            int limit,
            RetrievalConfig config,
            RetrievalFilters filters) {
        return searchInScopeDetailed(
                query, requestedScope, excludeIds, limit, config, filters, null);
    }

    /**
     * 内部详细检索入口，支持调用方显式开启或旁路知识图谱扩展通道。
     */
    public RetrievalOutcome searchInScopeDetailed(
            String query,
            RetrievalScope requestedScope,
            List<Long> excludeIds,
            int limit,
            RetrievalConfig config,
            RetrievalFilters filters,
            Boolean graphExpansionOverride) {
        RetrievalScope scope = requestedScope != null
                ? requestedScope : RetrievalScope.unscoped();
        if (profileModelResolver == null || scope.matchNone()) {
            return searchInScopeDetailedForProfile(
                    query, scope, excludeIds, limit, config, filters,
                    profileProvider.getActiveProfile(), graphExpansionOverride);
        }
        Map<Long, List<Long>> collectionIdsByProfile =
                resolveEmbeddingProfiles(scope);
        if (collectionIdsByProfile.size() > retrieval.getMaxEmbeddingProfileFanout()) {
            throw new RagException(
                    ErrorCode.EMBEDDING_PROFILE_FANOUT_LIMIT_EXCEEDED,
                    "The authorized retrieval scope spans more embedding profiles than this request allows");
        }
        if (collectionIdsByProfile.isEmpty()) {
            collectionIdsByProfile = Map.of(
                    profileProvider.getActiveProfile().id(), List.of());
        }
        if (collectionIdsByProfile.size() == 1) {
            EmbeddingProfile profile = profileProvider.findRequiredById(
                    collectionIdsByProfile.keySet().iterator().next());
            return searchInScopeDetailedForProfile(
                    query, scope, excludeIds, limit, config, filters, profile,
                    graphExpansionOverride);
        }

        List<RetrievalOutcome> outcomes = new ArrayList<>();
        for (Map.Entry<Long, List<Long>> profileEntry : collectionIdsByProfile.entrySet()) {
            EmbeddingProfile profile = profileProvider.findRequiredById(profileEntry.getKey());
            RetrievalScope profileScope = scope;
            if (scope.coverageMode() == CollectionCoverageMode.EACH_COLLECTION) {
                profileScope = RetrievalScope.selectedCollections(
                        profileEntry.getValue(), scope.documentIds(), scope.documentType(),
                        CollectionCoverageMode.EACH_COLLECTION);
            }
            RetrievalOutcome outcome = searchInScopeDetailedForProfile(
                    query, profileScope, excludeIds, limit, config, filters, profile,
                    graphExpansionOverride);
            if (hasIncompleteVectorBranch(outcome)) {
                throw new EmbeddingException(
                        "A required embedding profile could not complete retrieval: "
                                + profile.profileKey());
            }
            outcomes.add(outcome);
        }
        return mergeProfileOutcomes(
                outcomes, collectionIdsByProfile.keySet(), scope, limit);
    }

    private float resolveGraphWeight(Boolean graphExpansionOverride) {
        if (graphStore == null || Boolean.FALSE.equals(graphExpansionOverride)) {
            return 0.0f;
        }
        float configured = kgProperties != null && kgProperties.getRetrieval() != null
                ? kgProperties.getRetrieval().getWeight()
                : 0.0f;
        if (Boolean.TRUE.equals(graphExpansionOverride)) {
            return configured > 0.0f ? configured : 0.25f;
        }
        return kgProperties != null && kgProperties.isEnabled() && configured > 0.0f
                ? configured
                : 0.0f;
    }

    private RetrievalOutcome searchInScopeDetailedForProfile(
            String query,
            RetrievalScope requestedScope,
            List<Long> excludeIds,
            int limit,
            RetrievalConfig config,
            RetrievalFilters filters,
            EmbeddingProfile profile,
            Boolean graphExpansionOverride) {
        long startedAt = System.nanoTime();
        RetrievalScope scope = requestedScope != null
                ? requestedScope
                : RetrievalScope.unscoped();
        RetrievalFilters effectiveFilters = filters != null ? filters : RetrievalFilters.none();
        Map<String, Object> scopeSummary = RetrievalScopeSummary.from(
                null, scope, null, effectiveFilters, profile);
        List<RetrievalOutcome.QueryStat> queryStats = List.of(
                new RetrievalOutcome.QueryStat(0, query == null ? 0 : query.length()));
        if (scope.matchNone()) {
            RetrievalOutcomeCodes.Resolved resolved = RetrievalOutcomeCodes.resolve(
                    true, false, false, 0, null, null, 0, 0, false, 0);
            return new RetrievalOutcome(
                    UUID.randomUUID(),
                    List.of(),
                    query,
                    queryStats,
                    scopeSummary,
                    RetrievalScopeSummary.filterSummary(effectiveFilters),
                    List.of(),
                    null,
                    null,
                    resolved.outcomeCode(),
                    resolved.emptyReasonCode(),
                    elapsedMs(startedAt),
                    0);
        }

        log.debug("Executing hybrid search, queryChars={}", query == null ? 0 : query.length());
        FulltextSearchProvider fulltextProvider = selectFulltextProvider(query);
        int effectiveLimit = (config != null && config.getMaxResults() > 0)
                ? config.getMaxResults() : limit;
        int retrievalLimit = candidateRetrievalLimit(config, effectiveLimit);
        float vWeight = (config != null) ? (float) config.getVectorWeight() : retrieval.getVectorWeight();
        float fWeight = (config != null) ? (float) config.getFulltextWeight() : retrieval.getFulltextWeight();
        float gWeight = resolveGraphWeight(graphExpansionOverride);
        boolean graphActive = gWeight > 0.0f && graphStore != null;
        double minScore = config != null ? config.getMinScore() : retrieval.getMinScore();
        if (scope.coverageMode() == CollectionCoverageMode.EACH_COLLECTION) {
            validateCoverageBounds(scope, effectiveLimit);
            return searchEachCollection(
                    query, scope, excludeIds, effectiveLimit, retrievalLimit,
                    config, effectiveFilters, profile, fulltextProvider,
                    vWeight, fWeight, minScore, startedAt, scopeSummary,
                    queryStats);
        }
        RetrievalBranchStage vectorStage;
        RetrievalBranchStage fulltextStage;
        RetrievalBranchStage graphStage = null;
        List<RetrievalResult> fused;
        RetrievalBranchStage fusionStage = null;
        CompletableFuture<BranchExecution> graphFuture = graphActive
                ? CompletableFuture
                        .supplyAsync(dependencyTask(() -> runGraph(
                                query, scope, excludeIds, retrievalLimit * 2, effectiveFilters)), taskExecutor)
                        .orTimeout(retrievalTimeoutSeconds, TimeUnit.SECONDS)
                        .handle((value, error) -> error == null
                                ? value
                                : timeoutOrError(
                                        RetrievalBranchStage.GRAPH,
                                        graphStore.providerName(),
                                        error,
                                        "Graph search [" + graphStore.providerName() + "]"))
                : null;
        if (!isFulltextAvailable(config, fulltextProvider)) {
            BranchExecution vector = CompletableFuture
                    .supplyAsync(dependencyTask(() -> runVector(
                            query, scope, excludeIds, retrievalLimit, profile,
                            minScore, effectiveFilters)), taskExecutor)
                    .orTimeout(retrievalTimeoutSeconds, TimeUnit.SECONDS)
                    .handle((value, error) -> {
                        if (error != null) {
                            recordEmbeddingFailure(error, profile);
                        }
                        return error == null
                                ? value
                                : timeoutOrError(
                                        RetrievalBranchStage.VECTOR,
                                        "embedding",
                                        error,
                                        "Vector search");
                    })
                    .join();
            vectorStage = vector.stage();
            fulltextStage = new RetrievalBranchStage(
                    RetrievalBranchStage.FULLTEXT,
                    fulltextProvider.getName(),
                    RetrievalBranchStage.DISABLED,
                    0L, 0, 0, null);
            if (graphFuture != null) {
                BranchExecution graph = graphFuture.join();
                graphStage = graph.stage();
                long fusionStarted = System.nanoTime();
                fused = RetrievalUtils.fuseResults(
                        vector.results(), List.of(), graph.results(),
                        retrievalLimit, vWeight, 0.0f, gWeight);
                fusionStage = new RetrievalBranchStage(
                        RetrievalBranchStage.FUSION,
                        "weighted-rrf",
                        RetrievalBranchStage.SUCCESS,
                        elapsedMs(fusionStarted),
                        vector.results().size() + graph.results().size(),
                        fused.size(),
                        null);
            } else {
                fused = vector.results();
            }
        } else {
            CompletableFuture<BranchExecution> vectorFuture = CompletableFuture
                    .supplyAsync(dependencyTask(() -> runVector(
                            query, scope, excludeIds, retrievalLimit * 2, profile,
                            minScore, effectiveFilters)), taskExecutor)
                    .orTimeout(retrievalTimeoutSeconds, TimeUnit.SECONDS)
                    .handle((value, error) -> {
                        if (error != null) {
                            recordEmbeddingFailure(error, profile);
                        }
                        return error == null
                                ? value
                                : timeoutOrError(
                                        RetrievalBranchStage.VECTOR,
                                        "embedding",
                                        error,
                                        "Vector search");
                    });
            CompletableFuture<BranchExecution> fulltextFuture = CompletableFuture
                            .supplyAsync(dependencyTask(() -> runFulltext(
                            fulltextProvider, query, scope, excludeIds,
                            retrievalLimit * 2, minScore, profile, effectiveFilters)), taskExecutor)
                    .orTimeout(retrievalTimeoutSeconds, TimeUnit.SECONDS)
                    .handle((value, error) -> error == null
                            ? value
                            : timeoutOrError(
                                    RetrievalBranchStage.FULLTEXT,
                                    fulltextProvider.getName(),
                                    error,
                                    "Fulltext search [" + fulltextProvider.getName() + "]"));
            BranchExecution vector = vectorFuture.join();
            BranchExecution fulltext = fulltextFuture.join();
            BranchExecution graph = graphFuture != null ? graphFuture.join() : null;
            vectorStage = vector.stage();
            fulltextStage = fulltext.stage();
            if (graph != null) {
                graphStage = graph.stage();
            }
            long fusionStarted = System.nanoTime();
            List<RetrievalResult> graphResults = graph != null ? graph.results() : List.of();
            fused = graph != null
                    ? RetrievalUtils.fuseResults(
                            vector.results(), fulltext.results(), graphResults,
                            retrievalLimit, vWeight, fWeight, gWeight)
                    : RetrievalUtils.fuseResults(
                            vector.results(), fulltext.results(), retrievalLimit, vWeight, fWeight);
            fusionStage = new RetrievalBranchStage(
                    RetrievalBranchStage.FUSION,
                    "weighted-rrf",
                    RetrievalBranchStage.SUCCESS,
                    elapsedMs(fusionStarted),
                    vector.results().size() + fulltext.results().size() + graphResults.size(),
                    fused.size(),
                    null);
            log.debug("Vector search returned: {}, Fulltext({}) search returned: {}, Graph returned: {}",
                    vector.results().size(), fulltextProvider.getName(), fulltext.results().size(),
                    graphResults.size());
        }

        int rawCandidates = vectorStage.candidateCount()
                + fulltextStage.candidateCount()
                + (graphStage != null ? graphStage.candidateCount() : 0);
        RetrievalEmptyReasonProbe.Eligibility eligibility =
                RetrievalEmptyReasonProbe.Eligibility.unavailable();
        if (fused.isEmpty() && emptyReasonProbe != null) {
            eligibility = emptyReasonProbe.count(
                    scope, effectiveFilters, profile, probeTimeoutMs);
        }
        RetrievalOutcomeCodes.Resolved resolved = RetrievalOutcomeCodes.resolve(
                false,
                false,
                false,
                fused.size(),
                vectorStage,
                fulltextStage,
                eligibility.enabledDocuments(),
                eligibility.freshDocuments(),
                eligibility.failed(),
                rawCandidates);
        List<RetrievalBranchStage> stages = graphStage != null
                ? List.of(vectorStage, fulltextStage, graphStage)
                : List.of(vectorStage, fulltextStage);
        return new RetrievalOutcome(
                UUID.randomUUID(),
                fused,
                query,
                queryStats,
                scopeSummary,
                RetrievalScopeSummary.filterSummary(effectiveFilters),
                stages,
                fusionStage,
                null,
                resolved.outcomeCode(),
                resolved.emptyReasonCode(),
                elapsedMs(startedAt),
                rawCandidates);
    }

    private BranchExecution runGraph(
            String query,
            RetrievalScope scope,
            List<Long> excludeIds,
            int limit,
            RetrievalFilters filters) {
        long startedAt = System.nanoTime();
        GraphStore store = this.graphStore;
        if (store == null) {
            return disabledBranch(RetrievalBranchStage.GRAPH, "none");
        }
        try {
            RagKgProperties.Retrieval cfg = kgProperties != null && kgProperties.getRetrieval() != null
                    ? kgProperties.getRetrieval()
                    : new RagKgProperties.Retrieval();
            GraphExpansionRequest req = new GraphExpansionRequest(
                    query,
                    List.of(),
                    toGraphScope(scope),
                    cfg.getMaxHops(),
                    cfg.getSeedLimit(),
                    cfg.getDegreeCap(),
                    cfg.getMaxNodes(),
                    Math.min(Math.max(1, limit), cfg.getMaxEvidence()),
                    cfg.getDeadlineMs());
            GraphExpansionResult expansion = store.expand(req);
            List<RetrievalResult> hydrated = hydrateGraphEvidence(
                    expansion.evidence(), scope, excludeIds, filters, limit);
            return new BranchExecution(
                    new RetrievalBranchStage(
                            RetrievalBranchStage.GRAPH,
                            store.providerName(),
                            RetrievalBranchStage.SUCCESS,
                            elapsedMs(startedAt),
                            expansion.evidence().size(),
                            hydrated.size(),
                            null),
                    hydrated);
        } catch (Exception e) {
            log.warn("Graph search [{}] failed, falling back cleanly: {}",
                    store.providerName(), e.getMessage());
            return new BranchExecution(
                    new RetrievalBranchStage(
                            RetrievalBranchStage.GRAPH,
                            store.providerName(),
                            RetrievalBranchStage.ERROR,
                            elapsedMs(startedAt),
                            0,
                            0,
                            normalizeErrorCode(e)),
                    List.of());
        }
    }

    private static GraphRetrievalScope toGraphScope(RetrievalScope scope) {
        if (scope == null || scope.matchNone()) {
            return GraphRetrievalScope.matchNoneScope();
        }
        GraphRetrievalScope.CollectionFilter filter = switch (scope.collectionFilter()) {
            case NONE -> GraphRetrievalScope.CollectionFilter.NONE;
            case ANY_ASSIGNED -> GraphRetrievalScope.CollectionFilter.ANY_ASSIGNED;
            case SELECTED -> GraphRetrievalScope.CollectionFilter.SELECTED;
        };
        return new GraphRetrievalScope(
                filter,
                scope.collectionIds(),
                scope.documentIds(),
                scope.documentType(),
                false);
    }

    private List<RetrievalResult> hydrateGraphEvidence(
            List<GraphEvidenceRef> refs,
            RetrievalScope scope,
            List<Long> excludeIds,
            RetrievalFilters filters,
            int limit) {
        if (refs == null || refs.isEmpty()) {
            return List.of();
        }
        Set<Long> excludeSet = excludeIds == null || excludeIds.isEmpty()
                ? Set.of() : new HashSet<>(excludeIds);
        List<Long> docIds = refs.stream()
                .map(GraphEvidenceRef::documentId)
                .filter(id -> !excludeSet.contains(id))
                .distinct()
                .toList();
        if (docIds.isEmpty()) {
            return List.of();
        }
        RetrievalScopeSql.Fragment scopeFrag =
                RetrievalScopeSql.buildDocumentOnly(scope, filters);
        String sql = "SELECT c.document_id, c.chunk_index, c.chunk_text, "
                + "d.document_revision AS evidence_revision, "
                + "d.content_hash AS evidence_content_hash, "
                + "'KEYWORD' AS evidence_index_kind, "
                + "NULL::bigint AS evidence_profile_id, "
                + "s.local_index_generation AS evidence_generation, "
                + "s.chunker_version AS evidence_chunker, "
                + "(COALESCE(d.metadata, '{}'::jsonb) || jsonb_build_object('title', d.title, 'documentType', d.document_type)) AS metadata, "
                + "d.collection_id AS collection_id, "
                + "col.collection_key AS collection_key, "
                + "d.title AS document_title, d.source AS document_source, "
                + "d.original_filename AS original_filename "
                + "FROM rag_document_chunks c "
                + "JOIN rag_document_local_index_state s ON s.document_id = c.document_id "
                + "AND c.local_index_generation = s.local_index_generation "
                + "JOIN rag_documents d ON d.id = c.document_id "
                + "LEFT JOIN rag_collection col ON col.id = d.collection_id "
                + "WHERE c.document_id = ANY (?) "
                + "AND s.local_index_status = 'READY' "
                + "AND s.content_hash = d.content_hash "
                + "AND d.enabled = TRUE "
                + "AND d.source_deleted_at IS NULL "
                + "AND (d.collection_id IS NULL OR (col.deleted = FALSE AND col.enabled = TRUE AND col.purged_at IS NULL)) "
                + scopeFrag.sql();
        List<Object> args = new ArrayList<>();
        args.add(new SqlArrayValue("bigint", docIds.toArray(new Long[0])));
        args.addAll(scopeFrag.args());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, args.toArray());
        Map<String, Map<String, Object>> rowByKey = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            long docId = ((Number) row.get("document_id")).longValue();
            int chunkIdx = ((Number) row.get("chunk_index")).intValue();
            rowByKey.putIfAbsent(docId + ":" + chunkIdx, row);
            rowByKey.putIfAbsent(docId + ":*", row);
        }
        List<RetrievalResult> out = new ArrayList<>();
        for (GraphEvidenceRef ref : refs) {
            if (excludeSet.contains(ref.documentId())) {
                continue;
            }
            Map<String, Object> row = rowByKey.get(ref.documentId() + ":" + ref.chunkIndex());
            if (row == null) {
                row = rowByKey.get(ref.documentId() + ":*");
            }
            if (row == null) {
                continue;
            }
            RetrievalResult r = new RetrievalResult();
            r.setDocumentId(String.valueOf(row.get("document_id")));
            r.setChunkText((String) row.get("chunk_text"));
            r.setScore(ref.score());
            r.setVectorScore(0.0);
            r.setFulltextScore(0.0);
            r.setChunkIndex(((Number) row.get("chunk_index")).intValue());
            Map<String, Object> meta = new LinkedHashMap<>();
            Object rawMeta = row.get("metadata");
            if (rawMeta instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> entry : m.entrySet()) {
                    meta.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            meta.put("graphMinHop", ref.minHop());
            if (!ref.matchedEntities().isEmpty()) {
                meta.put("graphEntities", ref.matchedEntities());
            }
            if (!ref.matchedPredicates().isEmpty()) {
                meta.put("graphPredicates", ref.matchedPredicates());
            }
            r.setMetadata(meta);
            RetrievalResultProvenance.applyDocumentFields(r, row);
            out.add(r);
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    private RetrievalOutcome searchEachCollection(
            String query,
            RetrievalScope scope,
            List<Long> excludeIds,
            int effectiveLimit,
            int retrievalLimit,
            RetrievalConfig config,
            RetrievalFilters filters,
            EmbeddingProfile profile,
            FulltextSearchProvider fulltextProvider,
            float vectorWeight,
            float fulltextWeight,
            double minScore,
            long startedAt,
            Map<String, Object> baseScopeSummary,
            List<RetrievalOutcome.QueryStat> queryStats) {
        long deadlineNanos = startedAt + TimeUnit.SECONDS.toNanos(
                Math.max(1, retrievalTimeoutSeconds));
        boolean fulltextAvailable = isFulltextAvailable(config, fulltextProvider);
        int branchLimit = Math.min(
                MAX_COVERAGE_BRANCH_ROWS, Math.max(1, retrievalLimit) * 2);
        CompletableFuture<float[]> embeddingFuture = submitCoverageEmbedding(
                query, profile, deadlineNanos);
        Map<Long, List<RetrievalResult>> perCollectionResults = new LinkedHashMap<>();
        List<RetrievalBranchStage> vectorStages = new ArrayList<>();
        List<RetrievalBranchStage> fulltextStages = new ArrayList<>();
        Map<Long, Map<String, String>> collectionBranchStatuses = new LinkedHashMap<>();
        Map<Long, RetrievalScope> collectionScopes = new LinkedHashMap<>();
        Map<Long, CompletableFuture<BranchExecution>> fulltextFutures =
                new LinkedHashMap<>();
        int rawCandidates = 0;

        for (Long collectionId : scope.collectionIds()) {
            RetrievalScope collectionScope = RetrievalScope.selectedCollections(
                    List.of(collectionId), scope.documentIds(), scope.documentType(),
                    CollectionCoverageMode.GLOBAL);
            collectionScopes.put(collectionId, collectionScope);
            CompletableFuture<BranchExecution> fulltextFuture = fulltextAvailable
                    ? submitCoverageBranch(
                            RetrievalBranchStage.FULLTEXT,
                            fulltextProvider.getName(),
                            collectionId,
                            deadlineNanos,
                            () -> runFulltext(
                                    fulltextProvider, query, collectionScope,
                                    excludeIds, branchLimit, minScore,
                                    profile, filters))
                    : CompletableFuture.completedFuture(disabledBranch(
                            RetrievalBranchStage.FULLTEXT,
                            fulltextProvider.getName()));
            fulltextFutures.put(collectionId, fulltextFuture);
        }

        EmbeddingExecution embedding = awaitCoverageEmbedding(
                embeddingFuture, deadlineNanos, profile);
        Map<Long, CompletableFuture<BranchExecution>> vectorFutures =
                new LinkedHashMap<>();
        for (Long collectionId : scope.collectionIds()) {
            RetrievalScope collectionScope = collectionScopes.get(collectionId);
            CompletableFuture<BranchExecution> vectorFuture = embedding.vector() != null
                    ? submitCoverageBranch(
                            RetrievalBranchStage.VECTOR,
                            "embedding",
                            collectionId,
                            deadlineNanos,
                            () -> runVectorWithVector(
                                    collectionScope, excludeIds, branchLimit,
                                    profile, minScore, filters, embedding.vector()))
                    : CompletableFuture.completedFuture(vectorBranchForEmbedding(embedding));
            vectorFutures.put(collectionId, vectorFuture);
        }

        for (Long collectionId : scope.collectionIds()) {
            BranchExecution vector = awaitCoverageBranch(
                    vectorFutures.get(collectionId),
                    RetrievalBranchStage.VECTOR,
                    "embedding",
                    deadlineNanos,
                    "Vector search [collection=" + collectionId + "]");
            BranchExecution fulltext = awaitCoverageBranch(
                    fulltextFutures.get(collectionId),
                    RetrievalBranchStage.FULLTEXT,
                    fulltextProvider.getName(),
                    deadlineNanos,
                    "Fulltext search [collection=" + collectionId + "]");
            vectorStages.add(vector.stage());
            fulltextStages.add(fulltext.stage());
            rawCandidates += vector.stage().candidateCount()
                    + fulltext.stage().candidateCount();

            List<RetrievalResult> localResults = fulltextAvailable
                    ? RetrievalUtils.fuseResults(
                            vector.results(), fulltext.results(),
                            retrievalLimit, vectorWeight, fulltextWeight)
                    : vector.results();
            for (RetrievalResult result : localResults) {
                if (result != null && result.getCollectionId() == null) {
                    result.setCollectionId(collectionId);
                }
            }
            perCollectionResults.put(collectionId, sortCoverageResults(localResults));
            Map<String, String> statuses = new LinkedHashMap<>();
            statuses.put("vector", vector.stage().status());
            statuses.put("fulltext", fulltext.stage().status());
            collectionBranchStatuses.put(collectionId, Map.copyOf(statuses));
        }

        List<RetrievalResult> covered = selectCoverageResults(
                perCollectionResults, retrievalLimit);
        Map<Long, Integer> returnedCounts = countByCollection(
                scope.collectionIds(), covered);
        List<Long> incompleteCollectionIds = collectionBranchStatuses.entrySet().stream()
                .filter(entry -> entry.getValue().values().stream()
                        .anyMatch(HybridRetrieverService::isIncompleteBranchStatus))
                .map(Map.Entry::getKey)
                .toList();
        Map<String, Object> scopeSummary = RetrievalScopeSummary.withCollectionCoverage(
                baseScopeSummary, scope.coverageMode(), scope.collectionIds(),
                returnedCounts, incompleteCollectionIds, collectionBranchStatuses,
                !incompleteCollectionIds.isEmpty());
        RetrievalBranchStage vectorStage = aggregateStages(
                RetrievalBranchStage.VECTOR, "embedding", vectorStages);
        RetrievalBranchStage fulltextStage = aggregateStages(
                RetrievalBranchStage.FULLTEXT, fulltextProvider.getName(), fulltextStages);
        RetrievalBranchStage fusionStage = new RetrievalBranchStage(
                RetrievalBranchStage.FUSION,
                "weighted-rrf-per-collection",
                RetrievalBranchStage.SUCCESS,
                0L,
                Math.min(MAX_COVERAGE_RAW_ROWS, rawCandidates),
                covered.size(),
                null);

        RetrievalEmptyReasonProbe.Eligibility eligibility =
                RetrievalEmptyReasonProbe.Eligibility.unavailable();
        if (covered.isEmpty() && emptyReasonProbe != null) {
            eligibility = emptyReasonProbe.count(scope, filters, profile, probeTimeoutMs);
        }
        RetrievalOutcomeCodes.Resolved resolved = RetrievalOutcomeCodes.resolve(
                false,
                false,
                false,
                covered.size(),
                vectorStage,
                fulltextStage,
                eligibility.enabledDocuments(),
                eligibility.freshDocuments(),
                eligibility.failed(),
                Math.min(MAX_COVERAGE_RAW_ROWS, rawCandidates));
        return new RetrievalOutcome(
                UUID.randomUUID(),
                covered,
                query,
                queryStats,
                scopeSummary,
                RetrievalScopeSummary.filterSummary(filters),
                List.of(vectorStage, fulltextStage),
                fusionStage,
                null,
                resolved.outcomeCode(),
                resolved.emptyReasonCode(),
                elapsedMs(startedAt),
                Math.min(MAX_COVERAGE_RAW_ROWS, rawCandidates));
    }

    private Map<Long, List<Long>> resolveEmbeddingProfiles(RetrievalScope scope) {
        EmbeddingProfile defaultProfile = profileProvider.getActiveProfile();
        if (scope.collectionFilter() == RetrievalScope.CollectionFilter.SELECTED
                && !scope.collectionIds().isEmpty()) {
            return resolveProfilesForSelectedCollections(
                    scope.collectionIds(), scope.coverageMode());
        }
        RetrievalScopeSql.Fragment fragment = RetrievalScopeSql.buildDocumentOnly(
                scope, RetrievalFilters.none());
        String sql = "SELECT DISTINCT CASE WHEN d.collection_id IS NULL THEN ? "
                + "ELSE c.active_embedding_profile_id END AS profile_id, "
                + "d.collection_id FROM rag_documents d "
                + "LEFT JOIN rag_collection c ON c.id = d.collection_id "
                + "WHERE d.enabled = TRUE " + fragment.sql()
                + "AND (d.collection_id IS NULL OR c.active_embedding_profile_id IS NOT NULL) "
                + "ORDER BY profile_id, d.collection_id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                sql, prepend(defaultProfile.id(), fragment.args()));
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Long profileId = ((Number) row.get("profile_id")).longValue();
            Object collectionValue = row.get("collection_id");
            Long collectionId = collectionValue instanceof Number number
                    ? number.longValue() : null;
            result.computeIfAbsent(profileId, ignored -> new ArrayList<>());
            if (collectionId != null) {
                result.get(profileId).add(collectionId);
            }
        }
        result.replaceAll((ignored, collectionIds) -> collectionIds.stream()
                .distinct().toList());
        return result;
    }

    /** 已授权到具体 Collection 时，Profile 归属以 collection 表为准，无需扫描文档表。 */
    private Map<Long, List<Long>> resolveProfilesForSelectedCollections(
            List<Long> selectedIds,
            CollectionCoverageMode coverageMode) {
        List<Map<String, Object>> collections = jdbcTemplate.queryForList(
                "SELECT id, active_embedding_profile_id FROM rag_collection "
                        + "WHERE id = ANY (?) ORDER BY id",
                new org.springframework.jdbc.support.SqlArrayValue(
                        "bigint", selectedIds.toArray()));
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        for (Map<String, Object> collection : collections) {
            Object rawProfileId = collection.get("active_embedding_profile_id");
            if (!(rawProfileId instanceof Number number)) {
                if (coverageMode == CollectionCoverageMode.EACH_COLLECTION) {
                    throw new IllegalStateException(
                            "Collection embedding profile is not initialized");
                }
                continue;
            }
            long profileId = number.longValue();
            Long collectionId = ((Number) collection.get("id")).longValue();
            result.computeIfAbsent(profileId, ignored -> new ArrayList<>())
                    .add(collectionId);
        }
        return result;
    }

    private Object[] prepend(Object first, List<Object> rest) {
        List<Object> args = new ArrayList<>(rest.size() + 1);
        args.add(first);
        args.addAll(rest);
        return args.toArray();
    }

    private boolean hasIncompleteVectorBranch(RetrievalOutcome outcome) {
        if (outcome.vectorStage() != null
                && !RetrievalBranchStage.SUCCESS.equals(outcome.vectorStage().status())
                && !RetrievalBranchStage.DISABLED.equals(outcome.vectorStage().status())) {
            return true;
        }
        Object rawCoverage = outcome.scopeSummary().get("collectionCoverage");
        if (!(rawCoverage instanceof Map<?, ?> coverage)) {
            return false;
        }
        Object rawStatuses = coverage.get("collectionBranchStatuses");
        if (!(rawStatuses instanceof Map<?, ?> statuses)) {
            return false;
        }
        return statuses.values().stream().filter(Map.class::isInstance)
                .map(Map.class::cast)
                .map(status -> status.get("vector"))
                .anyMatch(status -> status != null
                        && !RetrievalBranchStage.SUCCESS.equals(status));
    }

    private RetrievalOutcome mergeProfileOutcomes(
            List<RetrievalOutcome> outcomes,
            Set<Long> profileIds,
            RetrievalScope scope,
            int requestedLimit) {
        Map<String, RankedProfileResult> byIdentity = new LinkedHashMap<>();
        List<RetrievalBranchStage> stages = new ArrayList<>();
        int rawCount = 0;
        long elapsed = 0;
        for (RetrievalOutcome outcome : outcomes) {
            stages.addAll(outcome.branchStages());
            rawCount = Math.min(MAX_COVERAGE_RAW_ROWS,
                    rawCount + outcome.rawCandidateCount());
            elapsed += outcome.elapsedMs();
            for (int rank = 0; rank < outcome.results().size(); rank++) {
                RetrievalResult result = outcome.results().get(rank);
                String key = result.getDocumentId() + ":" + result.getChunkIndex();
                RankedProfileResult current = byIdentity.get(key);
                double contribution = 1.0 / (60.0 + rank + 1);
                if (current == null) {
                    byIdentity.put(key, new RankedProfileResult(result, contribution));
                } else {
                    current.addContribution(contribution);
                }
            }
        }
        List<RetrievalResult> ranked = byIdentity.values().stream()
                .sorted(Comparator.comparingDouble(RankedProfileResult::score).reversed()
                        .thenComparing(value -> value.result().getDocumentId(),
                                Comparator.nullsFirst(String::compareTo))
                        .thenComparingInt(value -> value.result().getChunkIndex()))
                .map(value -> {
                    value.result().setScore(value.score() * 61.0 / profileIds.size());
                    return value.result();
                }).toList();
        List<RetrievalResult> merged = scope.coverageMode() == CollectionCoverageMode.EACH_COLLECTION
                ? CollectionCoverageMerger.retainCoverageInRankOrder(
                        ranked, scope.collectionIds(), requestedLimit)
                : ranked.stream().limit(Math.max(0, requestedLimit)).toList();
        Map<String, Object> summary = new LinkedHashMap<>(
                outcomes.isEmpty() ? Map.of() : outcomes.getFirst().scopeSummary());
        summary.put("embeddingProfileFanoutCount", profileIds.size());
        summary.put("embeddingProfileIds", profileIds.stream().sorted().toList());
        RetrievalBranchStage fusion = new RetrievalBranchStage(
                RetrievalBranchStage.FUSION, "reciprocal-rank-fusion-k60",
                RetrievalBranchStage.SUCCESS, 0L, rawCount, merged.size(), null);
        String outcomeCode = merged.isEmpty()
                ? RetrievalOutcomeCodes.NO_CANDIDATES
                : RetrievalOutcomeCodes.RESULTS_RETURNED;
        return new RetrievalOutcome(
                UUID.randomUUID(), merged,
                outcomes.isEmpty() ? null : outcomes.getFirst().originalQuery(),
                outcomes.isEmpty() ? List.of() : outcomes.getFirst().effectiveQueries(),
                summary,
                outcomes.isEmpty() ? Map.of() : outcomes.getFirst().filterSummary(),
                stages, fusion, null, outcomeCode,
                merged.isEmpty() ? outcomeCode : null,
                elapsed, rawCount);
    }

    private static final class RankedProfileResult {
        private final RetrievalResult result;
        private double score;

        private RankedProfileResult(RetrievalResult result, double score) {
            this.result = result;
            this.score = score;
        }

        private RetrievalResult result() { return result; }
        private double score() { return score; }
        private void addContribution(double contribution) { score += contribution; }
    }

    private void validateCoverageBounds(RetrievalScope scope, int limit) {
        if (scope.collectionIds().size() > MAX_COVERAGE_COLLECTIONS) {
            throw new IllegalArgumentException(
                    "EACH_COLLECTION coverage supports at most "
                            + MAX_COVERAGE_COLLECTIONS + " Collections");
        }
        if (limit < scope.collectionIds().size() || limit > 100) {
            throw new IllegalArgumentException(
                    "EACH_COLLECTION coverage requires limit between selected Collection count and 100");
        }
    }

    private CompletableFuture<float[]> submitCoverageEmbedding(
            String query, EmbeddingProfile profile, long deadlineNanos) {
        try {
            return CompletableFuture.supplyAsync(dependencyTask(() -> {
                if (remainingNanos(deadlineNanos) <= 0) {
                    throw new CompletionException(
                            new TimeoutException("Collection coverage deadline expired"));
                }
                float[] vector = modelFor(profile).embed(query);
                validateQueryVector(vector, profile);
                return vector;
            }), embeddingExecutor);
        } catch (RejectedExecutionException e) {
            CompletableFuture<float[]> rejected = new CompletableFuture<>();
            rejected.completeExceptionally(e);
            return rejected;
        }
    }

    private EmbeddingExecution awaitCoverageEmbedding(
            CompletableFuture<float[]> future, long deadlineNanos, EmbeddingProfile profile) {
        try {
            float[] vector = getBeforeDeadline(future, deadlineNanos);
            return new EmbeddingExecution(vector, null, RetrievalBranchStage.SUCCESS, 0L);
        } catch (TimeoutException e) {
            recordEmbeddingFailure(e, profile);
            return new EmbeddingExecution(
                    null, e, RetrievalBranchStage.TIMEOUT,
                    TimeUnit.SECONDS.toMillis(Math.max(1, retrievalTimeoutSeconds)));
        } catch (ExecutionException e) {
            Throwable cause = unwrap(e.getCause());
            if (cause instanceof RejectedExecutionException) {
                return new EmbeddingExecution(
                        null, cause, RetrievalBranchStage.CAPACITY_LIMITED, 0L);
            }
            recordEmbeddingFailure(cause, profile);
            return new EmbeddingExecution(
                    null, cause, RetrievalBranchStage.ERROR, 0L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            recordEmbeddingFailure(e, profile);
            return new EmbeddingExecution(
                    null, e, RetrievalBranchStage.ERROR, 0L);
        }
    }

    /**
     * 检索侧 embedding 失败的结构化日志与指标。
     *
     * <p>降级本身由分支状态（{@code TIMEOUT}/{@code ERROR}）表达，客户端仍拿到
     * 全文检索结果；这里补齐“哪个 provider、哪个调用点、哪个失败分类”，
     * traceId 由日志 MDC 携带。
     */
    private void recordEmbeddingFailure(Throwable error, EmbeddingProfile profile) {
        Throwable cause = unwrap(error);
        var details = com.springairag.core.resilience.UpstreamFailureClassifier.classify(cause);
        if (metricsService != null) {
            metricsService.recordUpstreamFailure("retrieval.embedding", profile.provider(), details);
        }
        log.warn("Retrieval embedding failed operation=retrieval.embedding provider={} profile={} "
                        + "reason={} retryable={}",
                profile.provider(), profile.profileKey(), details.reason(), details.retryable());
    }

    private CompletableFuture<BranchExecution> submitCoverageBranch(
            String branch,
            String provider,
            Long collectionId,
            long deadlineNanos,
            Supplier<BranchExecution> task) {
        if (remainingNanos(deadlineNanos) <= 0) {
            return CompletableFuture.completedFuture(terminalBranch(
                    branch, provider, RetrievalBranchStage.TIMEOUT,
                    "TIMEOUT", 0L));
        }
        if (!coverageBranchPermits.tryAcquire()) {
            return CompletableFuture.completedFuture(terminalBranch(
                    branch, provider, RetrievalBranchStage.CAPACITY_LIMITED,
                    "BRANCH_CAPACITY", 0L));
        }
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    if (remainingNanos(deadlineNanos) <= 0) {
                        return terminalBranch(
                                branch, provider, RetrievalBranchStage.TIMEOUT,
                                "TIMEOUT", 0L);
                    }
                    return task.get();
                } finally {
                    coverageBranchPermits.release();
                }
            }, taskExecutor);
        } catch (RejectedExecutionException e) {
            coverageBranchPermits.release();
            return CompletableFuture.completedFuture(terminalBranch(
                    branch, provider, RetrievalBranchStage.CAPACITY_LIMITED,
                    "EXECUTOR_REJECTED", 0L));
        }
    }

    private BranchExecution awaitCoverageBranch(
            CompletableFuture<BranchExecution> future,
            String branch,
            String provider,
            long deadlineNanos,
            String logPrefix) {
        try {
            return getBeforeDeadline(future, deadlineNanos);
        } catch (TimeoutException e) {
            return terminalBranch(
                    branch, provider, RetrievalBranchStage.TIMEOUT,
                    "TIMEOUT", TimeUnit.SECONDS.toMillis(
                            Math.max(1, retrievalTimeoutSeconds)));
        } catch (ExecutionException e) {
            Throwable cause = unwrap(e.getCause());
            log.warn("{} failed", logPrefix, cause);
            return terminalBranch(
                    branch, provider, RetrievalBranchStage.ERROR,
                    normalizeErrorCode(cause), 0L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return terminalBranch(
                    branch, provider, RetrievalBranchStage.ERROR,
                    "INTERRUPTED", 0L);
        }
    }

    private <T> T getBeforeDeadline(
            CompletableFuture<T> future, long deadlineNanos)
            throws InterruptedException, ExecutionException, TimeoutException {
        long remaining = remainingNanos(deadlineNanos);
        if (remaining <= 0 && !future.isDone()) {
            throw new TimeoutException("Collection coverage deadline expired");
        }
        return future.get(Math.max(0L, remaining), TimeUnit.NANOSECONDS);
    }

    private BranchExecution vectorBranchForEmbedding(EmbeddingExecution embedding) {
        String status = embedding.status();
        String errorCode = status.equals(RetrievalBranchStage.TIMEOUT)
                ? "TIMEOUT"
                : status.equals(RetrievalBranchStage.CAPACITY_LIMITED)
                        ? "EMBEDDING_CAPACITY" : normalizeErrorCode(embedding.error());
        return terminalBranch(
                RetrievalBranchStage.VECTOR,
                "embedding",
                status,
                errorCode,
                embedding.elapsedMs());
    }

    private BranchExecution terminalBranch(
            String branch, String provider, String status, String errorCode, long elapsedMs) {
        return new BranchExecution(
                new RetrievalBranchStage(
                        branch, provider, status, elapsedMs, 0, 0, errorCode),
                List.of());
    }

    private BranchExecution disabledBranch(String branch, String provider) {
        return terminalBranch(branch, provider, RetrievalBranchStage.DISABLED, null, 0L);
    }

    private static long remainingNanos(long deadlineNanos) {
        return deadlineNanos - System.nanoTime();
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException
                || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static boolean isIncompleteBranchStatus(String status) {
        return RetrievalBranchStage.ERROR.equals(status)
                || RetrievalBranchStage.TIMEOUT.equals(status)
                || RetrievalBranchStage.CAPACITY_LIMITED.equals(status);
    }

    private BranchExecution runVectorWithVector(
            RetrievalScope scope,
            List<Long> excludeIds,
            int limit,
            EmbeddingProfile profile,
            double minScore,
            RetrievalFilters filters,
            float[] queryVector) {
        long startedAt = System.nanoTime();
        try {
            List<Map<String, Object>> rows = executeVectorQuery(
                    queryVector, scope, limit, profile, filters);
            MappedVector mapped = mapVectorResultsDetailed(
                    rows, queryVector, excludeIds, minScore);
            return new BranchExecution(
                    new RetrievalBranchStage(
                            RetrievalBranchStage.VECTOR,
                            "embedding",
                            RetrievalBranchStage.SUCCESS,
                            elapsedMs(startedAt),
                            mapped.candidateCount(),
                            mapped.results().size(),
                            null),
                    mapped.results());
        } catch (Exception error) {
            log.warn("Vector search failed in collection coverage mode", error);
            return failedVector(error, elapsedMs(startedAt));
        }
    }

    private BranchExecution failedVector(Throwable error) {
        return failedVector(error, 0L);
    }

    private BranchExecution failedVector(Throwable error, long elapsedMs) {
        return new BranchExecution(
                new RetrievalBranchStage(
                        RetrievalBranchStage.VECTOR,
                        "embedding",
                        RetrievalBranchStage.ERROR,
                        elapsedMs,
                        0,
                        0,
                        normalizeErrorCode(error)),
                List.of());
    }

    private List<RetrievalResult> selectCoverageResults(
            Map<Long, List<RetrievalResult>> perCollectionResults,
            int limit) {
        return CollectionCoverageMerger.merge(perCollectionResults, limit);
    }

    private List<RetrievalResult> sortCoverageResults(List<RetrievalResult> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        return results.stream()
                .filter(java.util.Objects::nonNull)
                .sorted(this::compareCoverageResults)
                .toList();
    }

    private int compareCoverageResults(RetrievalResult left, RetrievalResult right) {
        int byScore = Double.compare(right.getScore(), left.getScore());
        if (byScore != 0) {
            return byScore;
        }
        int byDocument = Comparator.nullsFirst(String::compareTo)
                .compare(left.getDocumentId(), right.getDocumentId());
        if (byDocument != 0) {
            return byDocument;
        }
        return Integer.compare(left.getChunkIndex(), right.getChunkIndex());
    }

    private String coverageIdentity(RetrievalResult result) {
        if (result.getDocumentId() != null && result.hasChunkIndex()) {
            return result.getDocumentId() + ":" + result.getChunkIndex();
        }
        return "unidentified:" + System.identityHashCode(result);
    }

    private Map<Long, Integer> countByCollection(
            List<Long> collectionIds, List<RetrievalResult> results) {
        return CollectionCoverageMerger.countByCollection(collectionIds, results);
    }

    private RetrievalBranchStage aggregateStages(
            String branch,
            String provider,
            List<RetrievalBranchStage> stages) {
        if (stages.isEmpty()) {
            return new RetrievalBranchStage(
                    branch, provider, RetrievalBranchStage.DISABLED,
                    0L, 0, 0, null);
        }
        int candidates = stages.stream()
                .mapToInt(RetrievalBranchStage::candidateCount).sum();
        int results = stages.stream()
                .mapToInt(RetrievalBranchStage::resultCount).sum();
        long elapsed = stages.stream()
                .mapToLong(RetrievalBranchStage::elapsedMs).sum();
        String status = stages.stream().anyMatch(RetrievalBranchStage::succeeded)
                ? RetrievalBranchStage.SUCCESS
                : stages.stream().anyMatch(RetrievalBranchStage::timedOut)
                        ? RetrievalBranchStage.TIMEOUT
                : stages.stream().anyMatch(RetrievalBranchStage::failed)
                        ? RetrievalBranchStage.ERROR
                        : stages.stream().anyMatch(RetrievalBranchStage::capacityLimited)
                                ? RetrievalBranchStage.CAPACITY_LIMITED
                                : RetrievalBranchStage.DISABLED;
        String errorCode = status.equals(RetrievalBranchStage.ERROR)
                ? "COLLECTION_BRANCH_FAILURE" : null;
        return new RetrievalBranchStage(
                branch, provider, status, elapsed, candidates, results, errorCode);
    }

    private int candidateRetrievalLimit(RetrievalConfig config, int requestedLimit) {
        if (requestedLimit < 1
                || requestedLimit > 100
                || config == null
                || !config.isUseRerank()
                || !rerank.isEnabled()) {
            return requestedLimit;
        }
        String provider = rerank.getProvider() == null
                ? ""
                : rerank.getProvider().trim().toLowerCase();
        if (provider.equals("none") || provider.equals("noop") || provider.equals("off")) {
            return requestedLimit;
        }
        return Math.max(requestedLimit, rerank.getCandidateLimit());
    }

    private BranchExecution runVector(
            String query,
            RetrievalScope scope,
            List<Long> excludeIds,
            int limit,
            EmbeddingProfile profile,
            double minScore,
            RetrievalFilters filters) {
        long startedAt = System.nanoTime();
        try {
            float[] queryVector = modelFor(profile).embed(query);
            validateQueryVector(queryVector, profile);
            List<Map<String, Object>> rows =
                    executeVectorQuery(queryVector, scope, limit, profile, filters);
            MappedVector mapped = mapVectorResultsDetailed(
                    rows, queryVector, excludeIds, minScore);
            return new BranchExecution(
                    new RetrievalBranchStage(
                            RetrievalBranchStage.VECTOR,
                            "embedding",
                            RetrievalBranchStage.SUCCESS,
                            elapsedMs(startedAt),
                            mapped.candidateCount(),
                            mapped.results().size(),
                            null),
                    mapped.results());
        } catch (Exception e) {
            log.error("Vector search failed", e);
            return new BranchExecution(
                    new RetrievalBranchStage(
                            RetrievalBranchStage.VECTOR,
                            "embedding",
                            RetrievalBranchStage.ERROR,
                            elapsedMs(startedAt),
                            0,
                            0,
                            normalizeErrorCode(e)),
                    List.of());
        }
    }

    private EmbeddingModel modelFor(EmbeddingProfile profile) {
        return profileModelResolver == null
                ? embeddingModel : profileModelResolver.resolve(profile);
    }

    private BranchExecution runFulltext(
            FulltextSearchProvider provider,
            String query,
            RetrievalScope scope,
            List<Long> excludeIds,
            int limit,
            double minScore,
            EmbeddingProfile profile,
            RetrievalFilters filters) {
        long startedAt = System.nanoTime();
        try {
            FulltextSearchProvider.SearchResult detailed =
                    provider.searchInScopeDetailed(
                    query, scope, excludeIds, limit, minScore, profile.id(), filters);
            if (detailed.failed()) {
                return new BranchExecution(
                        new RetrievalBranchStage(
                                RetrievalBranchStage.FULLTEXT,
                                provider.getName(),
                                RetrievalBranchStage.ERROR,
                                elapsedMs(startedAt),
                                0,
                                0,
                                detailed.errorCode()),
                        List.of());
            }
            List<RetrievalResult> safe = detailed.results();
            return new BranchExecution(
                    new RetrievalBranchStage(
                            RetrievalBranchStage.FULLTEXT,
                            provider.getName(),
                            RetrievalBranchStage.SUCCESS,
                            elapsedMs(startedAt),
                            detailed.candidateCount(),
                            safe.size(),
                            null),
                    safe);
        } catch (Exception e) {
            log.error("Fulltext search [{}] failed", provider.getName(), e);
            return new BranchExecution(
                    new RetrievalBranchStage(
                            RetrievalBranchStage.FULLTEXT,
                            provider.getName(),
                            RetrievalBranchStage.ERROR,
                            elapsedMs(startedAt),
                            0,
                            0,
                            normalizeErrorCode(e)),
                    List.of());
        }
    }

    private BranchExecution timeoutOrError(
            String branch,
            String provider,
            Throwable error,
            String logPrefix) {
        boolean timeout = isTimeout(error);
        if (timeout) {
            log.warn("{} timed out after {}s, falling back to empty result: {}",
                    logPrefix, retrievalTimeoutSeconds, error.getMessage());
        } else {
            log.warn("{} failed, falling back to empty result: {}",
                    logPrefix, error.getMessage());
        }
        return new BranchExecution(
                new RetrievalBranchStage(
                        branch,
                        provider,
                        timeout ? RetrievalBranchStage.TIMEOUT : RetrievalBranchStage.ERROR,
                        retrievalTimeoutSeconds * 1000L,
                        0,
                        0,
                        timeout ? "TIMEOUT" : normalizeErrorCode(error)),
                Collections.emptyList());
    }

    private List<Map<String, Object>> executeVectorQuery(
            float[] queryVector,
            RetrievalScope retrievalScope,
            int limit,
            EmbeddingProfile profile,
            RetrievalFilters filters) {
        String vectorStr = RetrievalUtils.vectorToString(queryVector);
        String vectorColumn = EmbeddingVectorColumns.columnFor(profile.dimensions());
        String select = "SELECT e.id, e.chunk_text, d.document_revision AS evidence_revision, "
                + "d.content_hash AS evidence_content_hash, 'VECTOR' AS evidence_index_kind, "
                + "s.embedding_profile_id AS evidence_profile_id, s.request_generation AS evidence_generation, "
                + "s.chunker_version AS evidence_chunker, e.embedding_vector"
                + "::text AS embedding, e.document_id, e.chunk_index, "
                + currentMetadataSql() + ", "
                + "d.collection_id AS collection_id, "
                + "(SELECT c.collection_key FROM rag_collection c WHERE c.id = d.collection_id) AS collection_key, "
                + "d.title AS document_title, d.source AS document_source, "
                + "d.original_filename AS original_filename";
        RetrievalScopeSql.Fragment fragment =
                RetrievalScopeSql.build(retrievalScope, filters);
        // 规划 §5 D2：N:1 共享集合下，高选择性过滤命中的文档很少时，
        // 先用过滤条件把候选集取出来再精确排序（召回 100%，不受
        // hnsw.max_scan_tuples 截断影响）；候选集很大时才回到 HNSW 迭代扫描。
        if (shouldUsePrefilterExactScan(retrievalScope, filters, fragment)) {
            List<Map<String, Object>> exact = executePrefilterExactScan(
                    queryVector, limit, profile, fragment);
            if (exact != null) {
                return exact;
            }
        }
        String candidateScope = fragment.sql().isEmpty()
                ? ""
                : "AND e.document_id IN (SELECT d.id FROM rag_documents d "
                        + "WHERE d.enabled = TRUE " + fragment.sql() + ") ";
        String textChunker = descriptorProvider.textDescriptor().chunkerVersion();
        String jsonChunker = descriptorProvider.jsonRecordDescriptor().chunkerVersion();
        // 关键：ANN 排序必须留在只含 rag_embeddings 的 CTE 内，HNSW 才会被使用；
        // 新鲜度 JOIN 放到外层，仅对候选集（≤ VECTOR_MAX_CANDIDATES）求值。
        String sql = "WITH candidates AS MATERIALIZED ("
                + "SELECT e.id, e.document_id, e.chunk_index, e.chunk_text, e.metadata, "
                + "e.embedding_profile_id, e." + vectorColumn + " AS embedding_vector "
                + "FROM rag_embeddings e "
                + "WHERE e.embedding_profile_id = " + profile.id() + " "
                + "AND e." + vectorColumn + " IS NOT NULL "
                + candidateScope
                + "ORDER BY e." + vectorColumn + " <=> CAST(? AS vector) "
                + "LIMIT ?) "
                + select
                + " FROM candidates e "
                + "JOIN rag_document_embedding_state s ON s.document_id = e.document_id "
                + "AND s.embedding_profile_id = e.embedding_profile_id "
                + "JOIN rag_documents d ON d.id = e.document_id "
                + "WHERE s.status = 'COMPLETED' "
                + "AND s.content_hash = d.content_hash "
                + "AND s.chunker_version = CASE WHEN d.document_type = 'json-record' "
                + "THEN ? ELSE COALESCE(d.derivation_chunker_version, ?) END "
                + "AND d.enabled = true "
                + "ORDER BY e.embedding_vector <=> CAST(? AS vector), "
                + "e.document_id, e.chunk_index LIMIT ?";
        int candidateLimit = Math.min(VECTOR_MAX_CANDIDATES,
                Math.max(VECTOR_MIN_CANDIDATES, limit * VECTOR_CANDIDATE_MULTIPLIER));
        List<Object> args = new ArrayList<>();
        args.addAll(fragment.args());
        args.add(vectorStr);
        args.add(candidateLimit);
        // 占位符顺序必须与 SQL 一致：CASE 的 THEN 分支是 json-record（jsonChunker），
        // ELSE 分支是普通文档（textChunker）。
        args.add(jsonChunker);
        args.add(textChunker);
        args.add(vectorStr);
        args.add(limit);
        return executeVectorSqlWithHnswGuc(sql, args.toArray(), fragment);
    }

    /**
     * 是否启用「预过滤 + 精确排序」路径。
     *
     * <p>只在带高选择性过滤（JSONB 包含 / metadata 包含 / 显式文档集合）时才启用：
     * 没有过滤时 HNSW 直接给出全局近邻，预过滤没有意义。</p>
     *
     * <p>{@code prefilterExactScanMaxDocs = 0} 是规划 §8 的一键回退开关。</p>
     */
    private boolean shouldUsePrefilterExactScan(
            RetrievalScope retrievalScope,
            RetrievalFilters filters,
            RetrievalScopeSql.Fragment fragment) {
        int threshold = retrieval.getPrefilterExactScanMaxDocs();
        if (threshold <= 0) {
            return false;
        }
        boolean highSelectivity = (filters != null && !filters.isEmpty())
                || (retrievalScope != null && !retrievalScope.documentIds().isEmpty());
        return highSelectivity && !fragment.sql().isEmpty();
    }

    /**
     * 预过滤精确扫描：先按过滤条件取候选文档（上限 threshold + 1），
     * 命中数不超过阈值时直接对候选集做精确余弦排序。
     *
     * <p>返回 {@code null} 表示候选集过大，应回到 HNSW 迭代扫描路径。</p>
     */
    private List<Map<String, Object>> executePrefilterExactScan(
            float[] queryVector,
            int limit,
            EmbeddingProfile profile,
            RetrievalScopeSql.Fragment fragment) {
        int threshold = retrieval.getPrefilterExactScanMaxDocs();
        String vectorColumn = EmbeddingVectorColumns.columnFor(profile.dimensions());
        String probeSql = "SELECT d.id FROM rag_documents d "
                + "WHERE d.enabled = TRUE " + fragment.sql()
                + "LIMIT ?";
        List<Object> probeArgs = new ArrayList<>(fragment.args());
        probeArgs.add(threshold + 1);
        List<Long> documentIds = jdbcTemplate.query(
                probeSql,
                (rs, rowNum) -> rs.getLong(1),
                probeArgs.toArray());
        if (documentIds.size() > threshold) {
            // 候选集过大：交给 HNSW 迭代扫描处理更划算。
            return null;
        }
        if (documentIds.isEmpty()) {
            return List.of();
        }
        String vectorStr = RetrievalUtils.vectorToString(queryVector);
        String select = "SELECT e.id, e.chunk_text, d.document_revision AS evidence_revision, "
                + "d.content_hash AS evidence_content_hash, 'VECTOR' AS evidence_index_kind, "
                + "s.embedding_profile_id AS evidence_profile_id, s.request_generation AS evidence_generation, "
                + "s.chunker_version AS evidence_chunker, e.embedding_vector::text AS embedding, "
                + "e.document_id, e.chunk_index, "
                + currentMetadataSql() + ", "
                + "d.collection_id AS collection_id, "
                + "(SELECT c.collection_key FROM rag_collection c WHERE c.id = d.collection_id) AS collection_key, "
                + "d.title AS document_title, d.source AS document_source, "
                + "d.original_filename AS original_filename";
        // embedding_profile_id 必须是内联整数字面量：部分 HNSW 索引的谓词
        // 只有写成字面量，规划器才会命中该部分索引。
        String sql = "WITH candidates AS MATERIALIZED ("
                + "SELECT e.id, e.document_id, e.chunk_index, e.chunk_text, e.metadata, "
                + "e.embedding_profile_id, e." + vectorColumn + " AS embedding_vector "
                + "FROM rag_embeddings e "
                + "WHERE e.embedding_profile_id = " + profile.id() + " "
                + "AND e." + vectorColumn + " IS NOT NULL "
                + "AND e.document_id = ANY (?) "
                + "ORDER BY e." + vectorColumn + " <=> CAST(? AS vector) "
                + "LIMIT ?) "
                + select
                + " FROM candidates e "
                + "JOIN rag_document_embedding_state s ON s.document_id = e.document_id "
                + "AND s.embedding_profile_id = e.embedding_profile_id "
                + "JOIN rag_documents d ON d.id = e.document_id "
                + "WHERE s.status = 'COMPLETED' "
                + "AND s.content_hash = d.content_hash "
                + "AND s.chunker_version = CASE WHEN d.document_type = 'json-record' "
                + "THEN ? ELSE COALESCE(d.derivation_chunker_version, ?) END "
                + "AND d.enabled = true "
                + "ORDER BY e.embedding_vector <=> CAST(? AS vector), "
                + "e.document_id, e.chunk_index LIMIT ?";
        String textChunker = descriptorProvider.textDescriptor().chunkerVersion();
        String jsonChunker = descriptorProvider.jsonRecordDescriptor().chunkerVersion();
        List<Object> args = new ArrayList<>();
        args.add(documentIds.toArray(Long[]::new));
        args.add(vectorStr);
        args.add(Math.min(VECTOR_MAX_CANDIDATES,
                Math.max(VECTOR_MIN_CANDIDATES, limit * VECTOR_CANDIDATE_MULTIPLIER)));
        args.add(jsonChunker);
        args.add(textChunker);
        args.add(vectorStr);
        args.add(limit);
        return jdbcTemplate.queryForList(sql, args.toArray());
    }

    /**
     * 带过滤条件的向量检索必须在事务内执行 SET LOCAL，否则自动提交连接上语句结束即失效。
     * 若调用方已开启事务则直接复用，无需再次开启；SET LOCAL 随事务结束自动复位。
     */
    private List<Map<String, Object>> executeVectorSqlWithHnswGuc(
            String sql, Object[] args, RetrievalScopeSql.Fragment scopeFragment) {
        if (!hasVectorFilter(scopeFragment)) {
            return jdbcTemplate.queryForList(sql, args);
        }
        if (hnswSupport == null || !hnswSupport.enabled()) {
            return jdbcTemplate.queryForList(sql, args);
        }
        // GUC 值来自白名单枚举与正整数配置，绝不拼接任何外部/用户输入。
        String scanMode = hnswSupport.gucValue();
        int maxScanTuples = retrieval.getHnswMaxScanTuples();
        // 仅检测调用方是否已在事务中：只读取事务状态，不注册 after-commit 回调，
        // 因此不属于 WP7 后台任务清单的 after-commit 文件。
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            applyHnswGuc(scanMode, maxScanTuples);
            return jdbcTemplate.queryForList(sql, args);
        }
        if (hnswGucTransaction == null) {
            return jdbcTemplate.queryForList(sql, args);
        }
        return hnswGucTransaction.execute(status -> {
            applyHnswGuc(scanMode, maxScanTuples);
            return jdbcTemplate.queryForList(sql, args);
        });
    }

    private static boolean hasVectorFilter(RetrievalScopeSql.Fragment fragment) {
        String predicate = fragment == null ? "" : fragment.sql();
        return predicate.contains("collection_id")
                || predicate.contains("jsonb_payload")
                || predicate.contains("metadata")
                || predicate.contains("tenant_id");
    }

    private void applyHnswGuc(String scanMode, int maxScanTuples) {
        jdbcTemplate.execute("SET LOCAL hnsw.iterative_scan = " + scanMode);
        jdbcTemplate.execute("SET LOCAL hnsw.max_scan_tuples = " + maxScanTuples);
        // ef_search 是受校验的整数配置（[10,1000]），不含任何外部输入。
        jdbcTemplate.execute("SET LOCAL hnsw.ef_search = " + hnswSupport.efSearch());
    }

    private void validateQueryVector(float[] queryVector, EmbeddingProfile profile) {
        if (queryVector == null) {
            throw new IllegalStateException("Embedding model returned a null query vector");
        }
        if (queryVector.length != profile.dimensions()) {
            throw new IllegalStateException(
                    "Query embedding dimension mismatch for profile "
                            + profile.profileKey() + ": expected=" + profile.dimensions()
                            + ", actual=" + queryVector.length);
        }
        for (float value : queryVector) {
            if (!Float.isFinite(value)) {
                throw new IllegalStateException(
                        "Query embedding contains a non-finite value for profile "
                                + profile.profileKey());
            }
        }
    }

    private List<RetrievalResult> mapVectorResults(List<Map<String, Object>> rows,
                                                     float[] queryVector, List<Long> excludeIds,
                                                     double minScore) {
        return mapVectorResultsDetailed(rows, queryVector, excludeIds, minScore).results();
    }

    private MappedVector mapVectorResultsDetailed(
            List<Map<String, Object>> rows,
            float[] queryVector,
            List<Long> excludeIds,
            double minScore) {
        List<RetrievalResult> candidates = rows.stream()
                .filter(row -> isNotExcluded(row, excludeIds))
                .map(row -> {
                    float[] emb = RetrievalUtils.parseVector(row.get("embedding"));
                    double score = RetrievalUtils.cosineSimilarity(queryVector, emb);
                    return toRetrievalResult(row, score, score, 0.0);
                })
                .toList();
        List<RetrievalResult> filtered = candidates.stream()
                .filter(result -> result.getScore() >= minScore)
                .toList();
        return new MappedVector(candidates.size(), filtered);
    }

    private static long elapsedMs(long startedAtNanos) {
        return Math.max(0L, (System.nanoTime() - startedAtNanos) / 1_000_000L);
    }

    private String currentMetadataSql() {
        return "(COALESCE(e.metadata, '{}'::jsonb) "
                + "|| COALESCE(d.metadata, '{}'::jsonb) "
                + "|| jsonb_build_object("
                + "'title', d.title, 'documentType', d.document_type)) "
                + "AS metadata";
    }

    private static boolean isTimeout(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof TimeoutException) {
                return true;
            }
            if (current instanceof CompletionException
                    && current.getCause() instanceof TimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String normalizeErrorCode(Throwable error) {
        Throwable current = error;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        if (current == null) {
            return "ERROR";
        }
        String name = current.getClass().getSimpleName();
        if (current instanceof com.springairag.core.admission.DependencyCallException) {
            return current.getMessage();
        }
        if (current instanceof com.springairag.core.admission.AdmissionRejectedException) {
            return "EMBEDDING_CAPACITY";
        }
        return name.isBlank() ? "ERROR" : name;
    }

    private record BranchExecution(
            RetrievalBranchStage stage,
            List<RetrievalResult> results) {
        private BranchExecution {
            results = results == null ? List.of() : List.copyOf(results);
        }
    }

    private record EmbeddingExecution(
            float[] vector,
            Throwable error,
            String status,
            long elapsedMs) {
    }

    private record MappedVector(int candidateCount, List<RetrievalResult> results) {
        private MappedVector {
            results = results == null ? List.of() : List.copyOf(results);
        }
    }

    private boolean isNotExcluded(Map<String, Object> row, List<Long> excludeIds) {
        if (excludeIds == null || excludeIds.isEmpty()) return true;
        return !excludeIds.contains(((Number) row.get("id")).longValue());
    }

    private RetrievalResult toRetrievalResult(Map<String, Object> row, double score,
                                               double vectorScore, double fulltextScore) {
        RetrievalResult r = new RetrievalResult();
        r.setDocumentId(String.valueOf(row.get("document_id")));
        r.setChunkText((String) row.get("chunk_text"));
        r.setScore(score);
        r.setVectorScore(vectorScore);
        r.setFulltextScore(fulltextScore);
        r.setChunkIndex(((Number) row.get("chunk_index")).intValue());
        Object metadata = row.get("metadata");
        if (metadata instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> metaMap = (Map<String, Object>) metadata;
            r.setMetadata(metaMap);
        }
        RetrievalResultProvenance.applyDocumentFields(r, row);
        return r;
    }
}
