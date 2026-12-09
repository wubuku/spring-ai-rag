package com.springairag.core.controller;

import com.springairag.api.dto.DddmlDeleteByFileRequest;
import com.springairag.api.dto.DddmlDeleteByFileResponse;
import com.springairag.api.dto.DddmlSyncRequest;
import com.springairag.api.dto.DddmlSyncResponse;
import com.springairag.core.domainmodel.DddmlSyncService;
import com.springairag.core.security.ApiRoutePolicy;
import com.springairag.core.versioning.ApiVersion;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for two-layer DDDML domain-model synchronization and file tombstoning.
 *
 * <p>Registered only when {@code rag.domain-model.enabled=true} so default OpenAPI
 * and runtime surface remain completely unchanged.
 */
@RestController
@ApiVersion("v1")
@ApiRoutePolicy
@Validated
@Tag(name = "DDDML Domain Models", description = "Two-layer DDDML YAML/JSON model synchronization and tombstoning")
@ConditionalOnProperty(prefix = "rag.domain-model", name = "enabled", havingValue = "true")
@RequestMapping("/rag/domain-models/dddml")
public class RagDomainModelController {

    private final DddmlSyncService dddmlSyncService;

    public RagDomainModelController(DddmlSyncService dddmlSyncService) {
        this.dddmlSyncService = dddmlSyncService;
    }

    @PostMapping("/sync")
    @Operation(summary = "Atomically synchronize a DDDML model file (raw YAML + decomposed JSON records + optional KG projection)")
    public ResponseEntity<DddmlSyncResponse> sync(@Valid @RequestBody DddmlSyncRequest request) {
        return ResponseEntity.ok(dddmlSyncService.syncFile(request));
    }

    @PostMapping("/delete-by-file")
    @Operation(summary = "Atomically tombstone a DDDML model file's raw document and all decomposed units")
    public ResponseEntity<DddmlDeleteByFileResponse> deleteByFile(
            @Valid @RequestBody DddmlDeleteByFileRequest request) {
        return ResponseEntity.ok(dddmlSyncService.deleteByFile(request));
    }
}
