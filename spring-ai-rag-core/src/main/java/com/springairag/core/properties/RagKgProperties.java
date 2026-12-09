package com.springairag.core.properties;

/**
 * Configuration properties for PostgreSQL Knowledge Graph (PG-KG) projection
 * and graph-augmented hybrid retrieval.
 *
 * <p>Disabled by default ({@code rag.kg.enabled=false}, {@code rag.kg.retrieval.weight=0.0})
 * so existing deployments experience zero behavioral or query-latency changes unless opted in.
 */
public class RagKgProperties {

    private boolean enabled = false;
    private final Retrieval retrieval = new Retrieval();
    private final Worker worker = new Worker();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Retrieval getRetrieval() {
        return retrieval;
    }

    public Worker getWorker() {
        return worker;
    }

    public static class Retrieval {
        private float weight = 0.0f;
        private int maxHops = 2;
        private int seedLimit = 8;
        private int degreeCap = 12;
        private int maxNodes = 64;
        private int maxEvidence = 20;
        private long deadlineMs = 150L;

        public float getWeight() {
            return weight;
        }

        public void setWeight(float weight) {
            this.weight = weight;
        }

        public int getMaxHops() {
            return maxHops;
        }

        public void setMaxHops(int maxHops) {
            this.maxHops = maxHops;
        }

        public int getSeedLimit() {
            return seedLimit;
        }

        public void setSeedLimit(int seedLimit) {
            this.seedLimit = seedLimit;
        }

        public int getDegreeCap() {
            return degreeCap;
        }

        public void setDegreeCap(int degreeCap) {
            this.degreeCap = degreeCap;
        }

        public int getMaxNodes() {
            return maxNodes;
        }

        public void setMaxNodes(int maxNodes) {
            this.maxNodes = maxNodes;
        }

        public int getMaxEvidence() {
            return maxEvidence;
        }

        public void setMaxEvidence(int maxEvidence) {
            this.maxEvidence = maxEvidence;
        }

        public long getDeadlineMs() {
            return deadlineMs;
        }

        public void setDeadlineMs(long deadlineMs) {
            this.deadlineMs = deadlineMs;
        }
    }

    public static class Worker {
        private boolean enabled = false;
        private long pollIntervalMs = 5_000L;
        private int batchSize = 10;
        private int leaseSeconds = 120;
        private int maxAttempts = 5;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getPollIntervalMs() {
            return pollIntervalMs;
        }

        public void setPollIntervalMs(long pollIntervalMs) {
            this.pollIntervalMs = pollIntervalMs;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public int getLeaseSeconds() {
            return leaseSeconds;
        }

        public void setLeaseSeconds(int leaseSeconds) {
            this.leaseSeconds = leaseSeconds;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }
    }
}
