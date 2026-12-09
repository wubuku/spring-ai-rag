package com.springairag.api.dto;

import com.springairag.api.validation.NoNulCharacter;
import com.springairag.api.validation.ValidCollectionKey;
import com.springairag.api.validation.ValidSourceNamespace;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request to tombstone a DDDML file's raw document and all its decomposed units
 * in a single transaction.
 */
@Schema(description = "DDDML model file tombstone request")
public class DddmlDeleteByFileRequest {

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
    @Schema(description = "Relative file path to tombstone", example = "dddml/commerce.yaml")
    private String filePath;

    @Size(max = 128)
    @NoNulCharacter
    @Schema(description = "Optional deletion source revision")
    private String sourceRevision;

    @Size(max = 128)
    @NoNulCharacter
    @Schema(description = "Optional optimistic-concurrency expected source revision")
    private String expectedSourceRevision;

    public DddmlDeleteByFileRequest() {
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
}
