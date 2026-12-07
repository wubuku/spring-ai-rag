package com.springairag.core.controller;

import com.springairag.core.service.DocumentImportJobService;
import com.springairag.core.security.ApiRoutePolicy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * 大文档异步导入任务端点（WP6）。
 */
@RestController
@ApiRoutePolicy(access = ApiRoutePolicy.Access.METHOD_DEFAULT)
@RequestMapping("/api/v1/rag/documents/import-jobs")
@ConditionalOnProperty(
        prefix = "rag.import-jobs",
        name = "enabled",
        havingValue = "true")
public class DocumentImportJobController {

    private final DocumentImportJobService jobService;

    public DocumentImportJobController(DocumentImportJobService jobService) {
        this.jobService = jobService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentImportJobService.JobView> enqueue(
            @RequestParam("collectionKey") String collectionKey,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "sourceNamespace", required = false) String sourceNamespace,
            @RequestParam(value = "externalId", required = false) String externalId,
            @RequestParam(value = "converterStrategy", required = false) String converterStrategy,
            @RequestParam(value = "metadataJson", required = false) String metadataJson) throws IOException {
        DocumentImportJobService.JobView view = jobService.enqueue(
                collectionKey,
                file.getOriginalFilename(),
                file.getInputStream(),
                sourceNamespace,
                externalId,
                converterStrategy,
                metadataJson);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(view);
    }

    @GetMapping
    public List<DocumentImportJobService.JobView> list() {
        return jobService.listRecentJobs();
    }

    @GetMapping("/{jobUuid}")
    public DocumentImportJobService.JobView get(@PathVariable String jobUuid) {
        return jobService.getJob(jobUuid);
    }

    @DeleteMapping("/{jobUuid}")
    public ResponseEntity<Void> cancel(@PathVariable String jobUuid) {
        boolean cancelled = jobService.cancelJob(jobUuid);
        return cancelled ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
}
