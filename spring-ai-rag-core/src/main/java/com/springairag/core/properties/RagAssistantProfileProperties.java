package com.springairag.core.properties;

/**
 * Assistant Profile 与 Pinned Context 特性配置（默认关闭，向后兼容）。
 */
public class RagAssistantProfileProperties {

    private boolean enabled = false;
    private int maxPinnedDocumentsPerProfile = 16;
    private int defaultModelContextWindowTokens = 32768;
    private int defaultReservedOutputTokens = 4096;
    private double minRetrievedChunksBudgetRatio = 0.40;
    private double maxPinnedBudgetRatio = 0.35;
    private int guardrailWarningTokens = 4000;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public int getMaxPinnedDocumentsPerProfile() { return maxPinnedDocumentsPerProfile; }
    public void setMaxPinnedDocumentsPerProfile(int value) {
        if (value <= 0) throw new IllegalArgumentException("maxPinnedDocumentsPerProfile must be positive");
        this.maxPinnedDocumentsPerProfile = value;
    }

    public int getDefaultModelContextWindowTokens() { return defaultModelContextWindowTokens; }
    public void setDefaultModelContextWindowTokens(int value) {
        if (value < 1024) throw new IllegalArgumentException("defaultModelContextWindowTokens must be >= 1024");
        this.defaultModelContextWindowTokens = value;
    }

    public int getDefaultReservedOutputTokens() { return defaultReservedOutputTokens; }
    public void setDefaultReservedOutputTokens(int value) {
        if (value < 0) throw new IllegalArgumentException("defaultReservedOutputTokens must be >= 0");
        this.defaultReservedOutputTokens = value;
    }

    public double getMinRetrievedChunksBudgetRatio() { return minRetrievedChunksBudgetRatio; }
    public void setMinRetrievedChunksBudgetRatio(double value) {
        if (value <= 0.0 || value >= 0.9) {
            throw new IllegalArgumentException("minRetrievedChunksBudgetRatio must be in (0, 0.9)");
        }
        this.minRetrievedChunksBudgetRatio = value;
    }

    public double getMaxPinnedBudgetRatio() { return maxPinnedBudgetRatio; }
    public void setMaxPinnedBudgetRatio(double value) {
        if (value <= 0.0 || value >= 0.8) {
            throw new IllegalArgumentException("maxPinnedBudgetRatio must be in (0, 0.8)");
        }
        this.maxPinnedBudgetRatio = value;
    }

    public int getGuardrailWarningTokens() { return guardrailWarningTokens; }
    public void setGuardrailWarningTokens(int value) {
        if (value <= 0) throw new IllegalArgumentException("guardrailWarningTokens must be positive");
        this.guardrailWarningTokens = value;
    }
}
