package com.springairag.core.properties;

import java.time.Duration;

/**
 * 大文档异步导入任务队列配置（默认关闭，不改变现有同步上传 20 MB 限制）。
 */
public class RagImportJobProperties {

    private boolean enabled = false;
    private long maxUploadBytes = 150L * 1024 * 1024;
    private String stagingDir = "/tmp/spring-ai-rag/import-jobs";
    private Duration leaseDuration = Duration.ofMinutes(10);
    private Duration pollInterval = Duration.ofSeconds(5);
    private int maxAttempts = 3;
    private int workerConcurrency = 2;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public long getMaxUploadBytes() { return maxUploadBytes; }
    public void setMaxUploadBytes(long maxUploadBytes) {
        if (maxUploadBytes <= 0) throw new IllegalArgumentException("maxUploadBytes must be positive");
        this.maxUploadBytes = maxUploadBytes;
    }

    public String getStagingDir() { return stagingDir; }
    public void setStagingDir(String stagingDir) { this.stagingDir = stagingDir; }

    public Duration getLeaseDuration() { return leaseDuration; }
    public void setLeaseDuration(Duration leaseDuration) {
        if (leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("leaseDuration must be positive");
        }
        this.leaseDuration = leaseDuration;
    }

    public Duration getPollInterval() { return pollInterval; }
    public void setPollInterval(Duration pollInterval) {
        if (pollInterval == null || pollInterval.isZero() || pollInterval.isNegative()) {
            throw new IllegalArgumentException("pollInterval must be positive");
        }
        this.pollInterval = pollInterval;
    }

    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int maxAttempts) {
        if (maxAttempts <= 0) throw new IllegalArgumentException("maxAttempts must be positive");
        this.maxAttempts = maxAttempts;
    }

    public int getWorkerConcurrency() { return workerConcurrency; }
    public void setWorkerConcurrency(int workerConcurrency) {
        if (workerConcurrency <= 0) throw new IllegalArgumentException("workerConcurrency must be positive");
        this.workerConcurrency = workerConcurrency;
    }
}
