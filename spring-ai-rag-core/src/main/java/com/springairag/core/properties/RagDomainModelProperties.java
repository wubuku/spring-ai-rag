package com.springairag.core.properties;

/**
 * Configuration properties for DDDML domain-model two-layer ingestion and decomposition.
 *
 * <p>Disabled by default ({@code rag.domain-model.enabled=false}) so existing deployments
 * experience zero behavioral or OpenAPI surface changes unless opted in.
 */
public class RagDomainModelProperties {

    private boolean enabled = false;
    private int maxYamlBytes = 524_288;
    private int maxNestingDepth = 32;
    private int maxUnitsPerFile = 500;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxYamlBytes() {
        return maxYamlBytes;
    }

    public void setMaxYamlBytes(int maxYamlBytes) {
        this.maxYamlBytes = maxYamlBytes;
    }

    public int getMaxNestingDepth() {
        return maxNestingDepth;
    }

    public void setMaxNestingDepth(int maxNestingDepth) {
        this.maxNestingDepth = maxNestingDepth;
    }

    public int getMaxUnitsPerFile() {
        return maxUnitsPerFile;
    }

    public void setMaxUnitsPerFile(int maxUnitsPerFile) {
        this.maxUnitsPerFile = maxUnitsPerFile;
    }
}
