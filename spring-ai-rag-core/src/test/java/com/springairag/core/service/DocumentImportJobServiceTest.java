package com.springairag.core.service;

import com.springairag.core.entity.DocumentImportJobEntity;
import com.springairag.core.repository.DocumentImportJobRepository;
import com.springairag.core.config.RagProperties;
import com.springairag.core.exception.RagException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@DisplayName("DocumentImportJobService Unit Tests (WP6)")
class DocumentImportJobServiceTest {

    @Test
    @DisplayName("Stages upload, deduplicates active job by SHA-256, and claims lease via CAS")
    void stagesDeduplicatesAndClaimsViaCas(@TempDir Path tempDir) {
        RagProperties props = new RagProperties();
        props.getImportJobs().setEnabled(true);
        props.getImportJobs().setStagingDir(tempDir.toString());
        props.getImportJobs().setMaxUploadBytes(1024 * 1024);

        DocumentImportJobRepository repo = Mockito.mock(DocumentImportJobRepository.class);
        when(repo.findFirstByCollectionKeyAndContentSha256AndStatusInOrderByCreatedAtDesc(
                eq("books"), any(), any())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> {
            DocumentImportJobEntity e = inv.getArgument(0);
            e.setId(10L);
            return e;
        });

        DocumentImportJobService service = new DocumentImportJobService(repo, props, List.of());
        byte[] content = "# 书稿内容\n测试异步导入队列。".getBytes(StandardCharsets.UTF_8);

        DocumentImportJobService.JobView view = service.enqueue(
                "books", "book.md", new ByteArrayInputStream(content),
                "local-sync", "book-1", "AUTO", "{}");

        assertEquals("QUEUED", view.status());
        assertEquals("books", view.collectionKey());
        assertTrue(view.jobUuid().startsWith("imp-"));
        assertEquals(content.length, view.fileSizeBytes());

        // Verify CAS claim
        DocumentImportJobEntity queued = new DocumentImportJobEntity();
        queued.setId(10L);
        queued.setVersion(0L);
        queued.setStatus("QUEUED");
        when(repo.findClaimableJobs(any(), eq(3))).thenReturn(List.of(queued));
        when(repo.tryClaimLease(eq(10L), eq(0L), eq("worker-1"), any(), any())).thenReturn(1);
        when(repo.findById(10L)).thenReturn(Optional.of(queued));

        Optional<DocumentImportJobEntity> claimed = service.claimNextJob("worker-1");
        assertTrue(claimed.isPresent());
        assertEquals(10L, claimed.get().getId());
    }

    @Test
    @DisplayName("Rejects payload exceeding maxUploadBytes with 413")
    void rejectsOversizedUpload(@TempDir Path tempDir) {
        RagProperties props = new RagProperties();
        props.getImportJobs().setEnabled(true);
        props.getImportJobs().setStagingDir(tempDir.toString());
        props.getImportJobs().setMaxUploadBytes(10);

        DocumentImportJobService service = new DocumentImportJobService(
                Mockito.mock(DocumentImportJobRepository.class), props, List.of());

        assertThrows(RagException.class, () -> service.enqueue(
                "books", "big.pdf",
                new ByteArrayInputStream("0123456789ABCDEF".getBytes(StandardCharsets.UTF_8)),
                null, null, "AUTO", "{}"));
    }
}
