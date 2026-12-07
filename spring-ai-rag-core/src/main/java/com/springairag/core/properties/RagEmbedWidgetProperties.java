package com.springairag.core.properties;

/**
 * 公开 Embeddable Chat Widget 配置（默认关闭，fail-closed）。
 */
public class RagEmbedWidgetProperties {

    private boolean enabled = false;
    private boolean allowWildcardOrigin = false;
    private int defaultRateLimitPerMinute = 20;
    private long defaultDailyTokenQuota = 100_000L;
    private int defaultEstimatedReservationTokens = 2048;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public boolean isAllowWildcardOrigin() { return allowWildcardOrigin; }
    public void setAllowWildcardOrigin(boolean allowWildcardOrigin) {
        this.allowWildcardOrigin = allowWildcardOrigin;
    }

    public int getDefaultRateLimitPerMinute() { return defaultRateLimitPerMinute; }
    public void setDefaultRateLimitPerMinute(int value) {
        if (value <= 0) throw new IllegalArgumentException("defaultRateLimitPerMinute must be positive");
        this.defaultRateLimitPerMinute = value;
    }

    public long getDefaultDailyTokenQuota() { return defaultDailyTokenQuota; }
    public void setDefaultDailyTokenQuota(long value) {
        if (value < 0) throw new IllegalArgumentException("defaultDailyTokenQuota must be >= 0");
        this.defaultDailyTokenQuota = value;
    }

    public int getDefaultEstimatedReservationTokens() { return defaultEstimatedReservationTokens; }
    public void setDefaultEstimatedReservationTokens(int value) {
        if (value <= 0) throw new IllegalArgumentException("defaultEstimatedReservationTokens must be positive");
        this.defaultEstimatedReservationTokens = value;
    }
}
