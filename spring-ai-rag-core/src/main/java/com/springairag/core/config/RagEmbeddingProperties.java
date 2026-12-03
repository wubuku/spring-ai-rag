package com.springairag.core.config;

import com.springairag.core.properties.RagEmbeddingProfileProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Embedding Model Configuration
 */
public class RagEmbeddingProperties {

    private String apiKey = "";
    private String baseUrl = "https://api.siliconflow.cn";
    private String model = "BAAI/bge-m3";
    private int dimensions = 1024;
    private boolean requestDimensions;
    private String profileKey = EmbeddingProfileRegistry.DEFAULT_PROFILE_KEY;
    private String provider = "siliconflow";
    private String modelRevision = "unspecified";
    private String distanceMetric = "COSINE";
    private String normalization = "PROVIDER_DEFAULT";
    private Map<String, RagEmbeddingProfileProperties> profiles = new LinkedHashMap<>();
    /**
     * 应用启动时是否允许管理 HNSW 索引。
     *
     * <p>生产多租户编排以 {@code rag_app} 运行应用，而建索引由一次性
     * {@code rag_migrator} bootstrap 完成；应用角色只验证索引存在，避免给业务角色
     * DDL 权限。默认 {@code true} 保持单租户和既有部署零破坏。</p>
     */
    private boolean manageProfileIndexes = true;

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public int getDimensions() {
        return dimensions;
    }

    public void setDimensions(int dimensions) {
        this.dimensions = dimensions;
    }

    public boolean isRequestDimensions() {
        return requestDimensions;
    }

    public void setRequestDimensions(boolean requestDimensions) {
        this.requestDimensions = requestDimensions;
    }

    public String getProfileKey() {
        return profileKey;
    }

    public void setProfileKey(String profileKey) {
        this.profileKey = profileKey;
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getModelRevision() {
        return modelRevision;
    }

    public void setModelRevision(String modelRevision) {
        this.modelRevision = modelRevision;
    }

    public String getDistanceMetric() {
        return distanceMetric;
    }

    public void setDistanceMetric(String distanceMetric) {
        this.distanceMetric = distanceMetric;
    }

    public String getNormalization() {
        return normalization;
    }

    public void setNormalization(String normalization) {
        this.normalization = normalization;
    }

    public Map<String, RagEmbeddingProfileProperties> getProfiles() {
        return profiles;
    }

    public void setProfiles(Map<String, RagEmbeddingProfileProperties> profiles) {
        this.profiles = profiles == null ? new LinkedHashMap<>() : new LinkedHashMap<>(profiles);
    }

    public boolean isManageProfileIndexes() {
        return manageProfileIndexes;
    }

    public void setManageProfileIndexes(boolean manageProfileIndexes) {
        this.manageProfileIndexes = manageProfileIndexes;
    }

}
