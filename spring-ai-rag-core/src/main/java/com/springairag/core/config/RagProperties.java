package com.springairag.core.config;

import com.springairag.core.tenant.TenantProperties;
import com.springairag.core.properties.RagUsageProperties;
import com.springairag.core.properties.RagTracingProperties;
import com.springairag.core.properties.RagTimeoutProperties;
import com.springairag.core.properties.RagStructuredRecordProperties;
import com.springairag.core.properties.RagSseProperties;
import com.springairag.core.properties.RagSlowQueryProperties;
import com.springairag.core.properties.RagSecurityProperties;
import com.springairag.core.properties.RagRetrievalProperties;
import com.springairag.core.properties.RagRetrievalDiagnosticsProperties;
import com.springairag.core.properties.RagRerankProperties;
import com.springairag.core.properties.RagQueryRewriteProperties;
import com.springairag.core.properties.RagProxyProperties;
import com.springairag.core.properties.RagPdfProperties;
import com.springairag.core.properties.RagMemoryProperties;
import com.springairag.core.properties.RagLlmBudgetProperties;
import com.springairag.core.properties.RagIntegrationObservabilityProperties;
import com.springairag.core.properties.RagEvaluationProperties;
import com.springairag.core.properties.RagEmbeddingJobProperties;
import com.springairag.core.properties.RagDocumentProcessingProperties;
import com.springairag.core.properties.RagDocumentLifecycleProperties;
import com.springairag.core.properties.RagDataGovernanceProperties;
import com.springairag.core.properties.RagCorsProperties;
import com.springairag.core.properties.RagCollectionPurgeProperties;
import com.springairag.core.properties.RagCollectionProvisioningProperties;
import com.springairag.core.properties.RagCircuitBreakerProperties;
import com.springairag.core.properties.RagChunkProperties;
import com.springairag.core.properties.RagChatProperties;
import com.springairag.core.properties.RagCacheProperties;
import com.springairag.core.properties.RagAsyncProperties;
import com.springairag.core.properties.RagApiKeyRotationProperties;
import com.springairag.core.properties.RagApiKeyProvisioningProperties;
import com.springairag.core.properties.RagApiKeyExpiryAlertProperties;
import com.springairag.core.properties.RagAdmissionProperties;
import com.springairag.core.properties.RagAssistantProfileProperties;
import com.springairag.core.properties.RagDomainModelProperties;
import com.springairag.core.properties.RagEmbedWidgetProperties;
import com.springairag.core.properties.RagImportJobProperties;
import com.springairag.core.properties.RagKgProperties;
import com.springairag.core.properties.EmbeddingCircuitBreakerProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * RAG Unified Configuration Class
 *
 * <p>Consolidates all rag.* prefix business configuration, replacing scattered @Value injections.
 * Configuration is mapped from the rag: node in application.yml.
 *
 * <p>Example:
 * <pre>
 * rag:
 *   embedding:
 *     api-key: ${RAG_EMBEDDING_API_KEY}
 *     base-url: https://api.siliconflow.cn
 *     model: BAAI/bge-m3
 *     dimensions: 1024
 *   retrieval:
 *     vector-weight: 0.5
 *     fulltext-weight: 0.5
 *     default-limit: 10
 *     min-score: 0.3
 *   query-rewrite:
 *     enabled: true
 *     padding-count: 2
 *   rerank:
 *     enabled: false
 *     diversity-weight: 0.2
 *   memory:
 *     max-messages: 20
 *   chunk:
 *     default-chunk-size: 1000
 *     default-chunk-overlap: 100
 * </pre>
 */
@ConfigurationProperties(prefix = "rag")
public class RagProperties {
    private final RagAdmissionProperties admission = new RagAdmissionProperties();
    private final RagMultiInstanceProperties multiInstance =
            new RagMultiInstanceProperties();

    public RagAdmissionProperties getAdmission() { return admission; }

    public RagMultiInstanceProperties getMultiInstance() { return multiInstance; }

    private final RagEmbeddingProperties embedding = new RagEmbeddingProperties();
    private final RagRetrievalProperties retrieval = new RagRetrievalProperties();
    private final RagQueryRewriteProperties queryRewrite = new RagQueryRewriteProperties();
    private final RagRerankProperties rerank = new RagRerankProperties();
    private final RagMemoryProperties memory = new RagMemoryProperties();
    private final RagChunkProperties chunk = new RagChunkProperties();
    private final RagAsyncProperties async = new RagAsyncProperties();
    private final RagSecurityProperties security = new RagSecurityProperties();
    private final TenantProperties tenant = new TenantProperties();
    private final RagRateLimitProperties rateLimit = new RagRateLimitProperties();
    private final RagCorsProperties cors = new RagCorsProperties();
    private final RagCacheProperties cache = new RagCacheProperties();
    private final RagTracingProperties tracing = new RagTracingProperties();
    private final RagCircuitBreakerProperties circuitBreaker = new RagCircuitBreakerProperties();
    private final EmbeddingCircuitBreakerProperties embeddingCircuitBreaker = new EmbeddingCircuitBreakerProperties();
    private final RagTimeoutProperties timeout = new RagTimeoutProperties();
    private final RagProxyProperties proxy = new RagProxyProperties();
    private final RagSlowQueryProperties slowQuery = new RagSlowQueryProperties();
    private final RagSseProperties sse = new RagSseProperties();
    private final RagPdfProperties pdf = new RagPdfProperties();
    private final RagStructuredRecordProperties structuredRecords = new RagStructuredRecordProperties();
    private final RagChatProperties chat = new RagChatProperties();
    private final RagOpenAiCompatibilityProperties openAiCompatibility =
            new RagOpenAiCompatibilityProperties();
    private final RagEmbeddingJobProperties embeddingJobs =
            new RagEmbeddingJobProperties();
    private final RagRetrievalDiagnosticsProperties retrievalDiagnostics =
            new RagRetrievalDiagnosticsProperties();
    private final RagEvaluationProperties evaluation = new RagEvaluationProperties();
    private final RagDocumentLifecycleProperties documentLifecycle =
            new RagDocumentLifecycleProperties();
    private final RagDocumentProcessingProperties documentProcessing =
            new RagDocumentProcessingProperties();
    private final RagApiKeyProvisioningProperties apiKeyProvisioning =
            new RagApiKeyProvisioningProperties();
    private final RagApiKeyRotationProperties apiKeyRotation =
            new RagApiKeyRotationProperties();
    private final RagCollectionProvisioningProperties collectionProvisioning =
            new RagCollectionProvisioningProperties();
    private final RagUsageProperties usage = new RagUsageProperties();
    private final RagIntegrationObservabilityProperties integrationObservability =
            new RagIntegrationObservabilityProperties();
    private final RagCollectionPurgeProperties collectionPurge =
            new RagCollectionPurgeProperties();
    private final RagApiKeyExpiryAlertProperties apiKeyExpiryAlerts =
            new RagApiKeyExpiryAlertProperties();
    private final RagDataGovernanceProperties dataGovernance =
            new RagDataGovernanceProperties();
    private final RagLlmBudgetProperties llmBudget = new RagLlmBudgetProperties();
    private final RagAssistantProfileProperties assistantProfiles =
            new RagAssistantProfileProperties();
    private final RagImportJobProperties importJobs =
            new RagImportJobProperties();
    private final RagEmbedWidgetProperties embedWidget =
            new RagEmbedWidgetProperties();
    private final RagDomainModelProperties domainModel =
            new RagDomainModelProperties();
    private final RagKgProperties kg =
            new RagKgProperties();

    public RagEmbeddingProperties getEmbedding() {
        return embedding;
    }

    public RagRetrievalProperties getRetrieval() {
        return retrieval;
    }

    public RagQueryRewriteProperties getQueryRewrite() {
        return queryRewrite;
    }

    public RagRerankProperties getRerank() {
        return rerank;
    }

    public RagMemoryProperties getMemory() {
        return memory;
    }

    public RagChunkProperties getChunk() {
        return chunk;
    }

    public RagAsyncProperties getAsync() {
        return async;
    }

    public RagSecurityProperties getSecurity() {
        return security;
    }

    public TenantProperties getTenant() {
        return tenant;
    }

    public RagRateLimitProperties getRateLimit() {
        return rateLimit;
    }

    public RagCorsProperties getCors() {
        return cors;
    }

    public RagCacheProperties getCache() {
        return cache;
    }

    public RagTracingProperties getTracing() {
        return tracing;
    }

    public RagCircuitBreakerProperties getCircuitBreaker() {
        return circuitBreaker;
    }

    public EmbeddingCircuitBreakerProperties getEmbeddingCircuitBreaker() {
        return embeddingCircuitBreaker;
    }

    public RagTimeoutProperties getTimeout() {
        return timeout;
    }

    public RagProxyProperties getProxy() {
        return proxy;
    }

    public RagSlowQueryProperties getSlowQuery() {
        return slowQuery;
    }

    public RagSseProperties getSse() {
        return sse;
    }

    public RagStructuredRecordProperties getStructuredRecords() {
        return structuredRecords;
    }

    public RagChatProperties getChat() {
        return chat;
    }

    public RagOpenAiCompatibilityProperties getOpenAiCompatibility() {
        return openAiCompatibility;
    }

    public RagEmbeddingJobProperties getEmbeddingJobs() {
        return embeddingJobs;
    }

    public RagRetrievalDiagnosticsProperties getRetrievalDiagnostics() {
        return retrievalDiagnostics;
    }

    public RagEvaluationProperties getEvaluation() {
        return evaluation;
    }

    public RagDocumentLifecycleProperties getDocumentLifecycle() {
        return documentLifecycle;
    }

    public RagDocumentProcessingProperties getDocumentProcessing() {
        return documentProcessing;
    }

    public RagApiKeyProvisioningProperties getApiKeyProvisioning() {
        return apiKeyProvisioning;
    }

    public RagApiKeyRotationProperties getApiKeyRotation() {
        return apiKeyRotation;
    }

    public RagCollectionProvisioningProperties getCollectionProvisioning() {
        return collectionProvisioning;
    }

    public RagUsageProperties getUsage() {
        return usage;
    }

    public RagIntegrationObservabilityProperties getIntegrationObservability() {
        return integrationObservability;
    }

    public RagCollectionPurgeProperties getCollectionPurge() {
        return collectionPurge;
    }

    public RagApiKeyExpiryAlertProperties getApiKeyExpiryAlerts() {
        return apiKeyExpiryAlerts;
    }

    public RagDataGovernanceProperties getDataGovernance() {
        return dataGovernance;
    }

    public RagLlmBudgetProperties getLlmBudget() {
        return llmBudget;
    }

    public RagAssistantProfileProperties getAssistantProfiles() {
        return assistantProfiles;
    }

    public RagImportJobProperties getImportJobs() {
        return importJobs;
    }

    public RagEmbedWidgetProperties getEmbedWidget() {
        return embedWidget;
    }

    public RagDomainModelProperties getDomainModel() {
        return domainModel;
    }

    public RagKgProperties getKg() {
        return kg;
    }
}
