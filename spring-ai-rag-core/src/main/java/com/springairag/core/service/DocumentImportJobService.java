package com.springairag.core.service;

import com.springairag.core.entity.DocumentImportJobEntity;
import com.springairag.core.repository.DocumentImportJobRepository;
import com.springairag.api.enums.ErrorCode;
import com.springairag.core.config.RagProperties;
import com.springairag.core.exception.RagException;
import com.springairag.core.service.DocumentTextExtractor;
import com.springairag.core.service.pdf.PdfConverter;
import com.springairag.core.tenant.TenantContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 大文档异步导入任务服务（WP6）。
 *
 * <p>默认关闭（{@code rag.import-jobs.enabled=false}）；不改变现有同步上传 20 MB 限制。
 * 支持流式落盘至受控临时目录、SHA-256 幂等去重、无悲观锁 CAS 租约认领与分层转换路由。</p>
 */
@Service
public class DocumentImportJobService {

    private final DocumentImportJobRepository jobRepository;
    private final RagProperties ragProperties;
    private final List<PdfConverter> pdfConverters;

    public DocumentImportJobService(
            DocumentImportJobRepository jobRepository,
            RagProperties ragProperties,
            List<PdfConverter> pdfConverters) {
        this.jobRepository = jobRepository;
        this.ragProperties = ragProperties;
        this.pdfConverters = pdfConverters == null ? List.of() : List.copyOf(pdfConverters);
    }

    public boolean isEnabled() {
        return ragProperties.getImportJobs().isEnabled();
    }

    public record JobView(
            String jobUuid,
            String collectionKey,
            String sourceNamespace,
            String externalId,
            String filename,
            String contentSha256,
            long fileSizeBytes,
            String converterStrategy,
            String status,
            int progressPages,
            Integer totalPages,
            Long documentId,
            String errorCode,
            String errorMessage,
            int attemptCount,
            Instant createdAt,
            Instant updatedAt) {
    }

    @Transactional
    public JobView enqueue(
            String collectionKey,
            String filename,
            InputStream contentStream,
            String sourceNamespace,
            String externalId,
            String converterStrategy,
            String metadataJson) {
        if (collectionKey == null || collectionKey.isBlank()) {
            throw new RagException(ErrorCode.BAD_REQUEST, "collectionKey is required");
        }
        if (filename == null || filename.isBlank()) {
            throw new RagException(ErrorCode.BAD_REQUEST, "filename is required");
        }
        long maxBytes = ragProperties.getImportJobs().getMaxUploadBytes();
        String jobUuid = "imp-" + UUID.randomUUID().toString().replace("-", "");
        Path stagingRoot = Paths.get(ragProperties.getImportJobs().getStagingDir());
        Path stagedFile = stagingRoot.resolve(jobUuid + "-" + sanitizeFilename(filename));

        long written = 0;
        String sha256;
        try {
            Files.createDirectories(stagingRoot);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (DigestInputStream dis = new DigestInputStream(contentStream, digest);
                 OutputStream out = Files.newOutputStream(stagedFile)) {
                byte[] buf = new byte[16384];
                int read;
                while ((read = dis.read(buf)) != -1) {
                    written += read;
                    if (written > maxBytes) {
                        out.close();
                        Files.deleteIfExists(stagedFile);
                        throw new RagException(ErrorCode.PAYLOAD_TOO_LARGE,
                                "Upload exceeds async import-jobs max-upload-bytes: " + maxBytes);
                    }
                    out.write(buf, 0, read);
                }
            }
            if (written == 0) {
                Files.deleteIfExists(stagedFile);
                throw new RagException(ErrorCode.BAD_REQUEST, "Uploaded file is empty");
            }
            sha256 = HexFormat.of().formatHex(digest.digest());
        } catch (RagException e) {
            throw e;
        } catch (Exception e) {
            deleteQuietly(stagedFile);
            throw new RagException(ErrorCode.INTERNAL_ERROR, "Failed to stage import file: " + e.getMessage());
        }

        Optional<DocumentImportJobEntity> existing =
                jobRepository.findFirstByCollectionKeyAndContentSha256AndStatusInOrderByCreatedAtDesc(
                        collectionKey.trim(), sha256, List.of("QUEUED", "RUNNING"));
        if (existing.isPresent()) {
            deleteQuietly(stagedFile);
            return toView(existing.get());
        }

        DocumentImportJobEntity entity = new DocumentImportJobEntity();
        entity.setTenantId(currentTenantId());
        entity.setJobUuid(jobUuid);
        entity.setCollectionKey(collectionKey.trim());
        entity.setSourceNamespace(sourceNamespace);
        entity.setExternalId(externalId);
        entity.setFilename(filename);
        entity.setContentSha256(sha256);
        entity.setFileSizeBytes(written);
        entity.setStoragePath(stagedFile.toAbsolutePath().toString());
        entity.setConverterStrategy(
                converterStrategy == null || converterStrategy.isBlank() ? "AUTO" : converterStrategy.trim().toUpperCase());
        entity.setStatus("QUEUED");
        entity.setMetadataJson(metadataJson == null || metadataJson.isBlank() ? "{}" : metadataJson);
        return toView(jobRepository.save(entity));
    }

    @Transactional(readOnly = true)
    public JobView getJob(String jobUuid) {
        DocumentImportJobEntity entity = jobRepository.findByJobUuid(jobUuid)
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Import job not found: " + jobUuid));
        return toView(entity);
    }

    @Transactional(readOnly = true)
    public List<JobView> listRecentJobs() {
        return jobRepository.findTop50ByOrderByCreatedAtDesc().stream()
                .map(this::toView)
                .toList();
    }

    @Transactional
    public boolean cancelJob(String jobUuid) {
        return jobRepository.cancelByJobUuid(jobUuid, Instant.now()) > 0;
    }

    @Transactional
    public Optional<DocumentImportJobEntity> claimNextJob(String workerId) {
        Instant now = Instant.now();
        List<DocumentImportJobEntity> candidates = jobRepository.findClaimableJobs(
                now, ragProperties.getImportJobs().getMaxAttempts());
        Instant expiresAt = now.plus(ragProperties.getImportJobs().getLeaseDuration());
        for (DocumentImportJobEntity candidate : candidates) {
            int updated = jobRepository.tryClaimLease(
                    candidate.getId(), candidate.getVersion(), workerId, expiresAt, now);
            if (updated == 1) {
                return jobRepository.findById(candidate.getId());
            }
        }
        return Optional.empty();
    }

    public String extractStagedContent(DocumentImportJobEntity job) throws IOException {
        Path file = Paths.get(job.getStoragePath());
        if (!Files.isRegularFile(file)) {
            throw new IOException("Staged file missing: " + job.getStoragePath());
        }
        String lower = job.getFilename().toLowerCase();
        if (!lower.endsWith(".pdf")) {
            byte[] bytes = Files.readAllBytes(file);
            return DocumentTextExtractor.extract(job.getFilename(), bytes).text();
        }
        Path workDir = Files.createTempDirectory("rag-import-out-");
        try {
            for (PdfConverter converter : pdfConverters) {
                if (!converter.isAvailable()) continue;
                if (!"AUTO".equalsIgnoreCase(job.getConverterStrategy())
                        && !converter.getName().equalsIgnoreCase(job.getConverterStrategy())) {
                    continue;
                }
                if (converter.convert(file, workDir)) {
                    String baseName = job.getFilename().endsWith(".pdf")
                            ? job.getFilename().substring(0, job.getFilename().length() - 4)
                            : job.getFilename();
                    Path md = workDir.resolve(baseName).resolve(baseName + ".md");
                    if (Files.isRegularFile(md)) {
                        String text = Files.readString(md, StandardCharsets.UTF_8);
                        if (!text.isBlank()) {
                            return text;
                        }
                    }
                }
            }
            byte[] bytes = Files.readAllBytes(file);
            return DocumentTextExtractor.extract(job.getFilename(), bytes).text();
        } finally {
            deleteDirectoryQuietly(workDir);
        }
    }

    private JobView toView(DocumentImportJobEntity e) {
        return new JobView(
                e.getJobUuid(),
                e.getCollectionKey(),
                e.getSourceNamespace(),
                e.getExternalId(),
                e.getFilename(),
                e.getContentSha256(),
                e.getFileSizeBytes(),
                e.getConverterStrategy(),
                e.getStatus(),
                e.getProgressPages(),
                e.getTotalPages(),
                e.getDocumentId(),
                e.getErrorCode(),
                e.getErrorMessage(),
                e.getAttemptCount(),
                e.getCreatedAt(),
                e.getUpdatedAt());
    }

    private static String sanitizeFilename(String filename) {
        return filename.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(DocumentImportJobService::deleteQuietly);
        } catch (IOException ignored) {
        }
    }

    private String currentTenantId() {
        String tid = TenantContext.currentTenantId();
        return (tid == null || tid.isBlank()) ? "default" : tid;
    }
}
