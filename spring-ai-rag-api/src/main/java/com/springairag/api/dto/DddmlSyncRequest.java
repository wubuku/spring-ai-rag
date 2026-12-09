package com.springairag.api.dto;

import com.springairag.api.validation.NoNulCharacter;
import com.springairag.api.validation.ValidCollectionKey;
import com.springairag.api.validation.ValidSourceNamespace;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request to atomically synchronize a single DDDML YAML/JSON model file into
 * the two-layer storage (raw source + decomposed JSON records) and optional
 * deterministic Knowledge Graph projection.
 */
@Schema(description = "DDDML model file two-layer sync request")
public class DddmlSyncRequest {

    @NotBlank
    @ValidCollectionKey
    @Schema(description = "Target Collection stable key", example = "commerce-domain:v1")
    private String collectionKey;

    @ValidSourceNamespace
    @Schema(description = "Optional source namespace (defaults to 'default')", example = "default")
    private String sourceNamespace;

    @NotBlank
    @Size(max = 512)
    @NoNulCharacter(message = "filePath must not contain NUL (U+0000) characters")
    @Schema(description = "Stable relative file path within the model repository", example = "dddml/commerce.yaml")
    private String filePath;

    @NotBlank
    @Size(max = 524288)
    @NoNulCharacter(message = "yamlContent must not contain NUL (U+0000) characters")
    @Schema(description = "DDDML YAML or JSON content (JSON-compatible YAML subset)")
    private String yamlContent;

    @Size(max = 128)
    @NoNulCharacter
    @Schema(description = "Optional caller-supplied source revision (e.g. git commit or monotonic version)")
    private String sourceRevision;

    @Size(max = 128)
    @NoNulCharacter
    @Schema(description = "Optional optimistic-concurrency expected source revision")
    private String expectedSourceRevision;

    @Size(max = 128)
    @NoNulCharacter
    @Schema(description = "Optional repository name metadata")
    private String repoName;

    @Size(max = 128)
    @NoNulCharacter
    @Schema(description = "Optional project name metadata")
    private String project;

    @Size(max = 128)
    @NoNulCharacter
    @Schema(description = "Optional branch name metadata")
    private String branch;

    @Size(max = 128)
    @NoNulCharacter
    @Schema(description = "Optional git commit SHA metadata")
    private String commitSha;

    @Schema(description = "Whether decomposed JSON record units should trigger embedding (defaults to true; raw YAML always skips embedding)")
    private Boolean embedUnits;

    @Schema(description = "Whether deterministic KG projection should run when rag.kg.enabled=true (defaults to true)")
    private Boolean projectGraph;

    public DddmlSyncRequest() {
    }

    public String getCollectionKey() {
        return collectionKey;
    }

    public void setCollectionKey(String collectionKey) {
        this.collectionKey = collectionKey;
    }

    public String getSourceNamespace() {
        return sourceNamespace;
    }

    public void setSourceNamespace(String sourceNamespace) {
        this.sourceNamespace = sourceNamespace;
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public String getYamlContent() {
        return yamlContent;
    }

    public void setYamlContent(String yamlContent) {
        this.yamlContent = yamlContent;
    }

    public String getSourceRevision() {
        return sourceRevision;
    }

    public void setSourceRevision(String sourceRevision) {
        this.sourceRevision = sourceRevision;
    }

    public String getExpectedSourceRevision() {
        return expectedSourceRevision;
    }

    public void setExpectedSourceRevision(String expectedSourceRevision) {
        this.expectedSourceRevision = expectedSourceRevision;
    }

    public String getRepoName() {
        return repoName;
    }

    public void setRepoName(String repoName) {
        this.repoName = repoName;
    }

    public String getProject() {
        return project;
    }

    public void setProject(String project) {
        this.project = project;
    }

    public String getBranch() {
        return branch;
    }

    public void setBranch(String branch) {
        this.branch = branch;
    }

    public String getCommitSha() {
        return commitSha;
    }

    public void setCommitSha(String commitSha) {
        this.commitSha = commitSha;
    }

    public Boolean getEmbedUnits() {
        return embedUnits;
    }

    public void setEmbedUnits(Boolean embedUnits) {
        this.embedUnits = embedUnits;
    }

    public Boolean getProjectGraph() {
        return projectGraph;
    }

    public void setProjectGraph(Boolean projectGraph) {
        this.projectGraph = projectGraph;
    }
}
