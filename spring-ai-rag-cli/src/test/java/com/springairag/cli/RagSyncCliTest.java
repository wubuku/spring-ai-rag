package com.springairag.cli;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("RagSyncCli Idempotent Push & Export/Apply Tests (WP8)")
class RagSyncCliTest {

    @Test
    @DisplayName("Push parses frontmatter, uploads once, and skips unchanged files on second run")
    void pushIsIdempotentAndParsesFrontmatter(@TempDir Path tempDir) throws Exception {
        AtomicInteger upsertCount = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/v1/rag/documents/upsert", exchange -> {
            upsertCount.incrementAndGet();
            byte[] resp = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        try {
            Path kb = tempDir.resolve("kb");
            Files.createDirectories(kb);
            Files.writeString(kb.resolve("post-1.md"), """
                    ---
                    title: "关于 AI 编程"
                    attribution: self
                    published_at: 2026-01-15
                    visibility_tier: public
                    ---
                    这是正文内容。
                    """, StandardCharsets.UTF_8);

            String url = "http://localhost:" + server.getAddress().getPort();
            RagSyncCli cli = new RagSyncCli();

            RagSyncCli.PushSummary first = cli.pushDirectory(url, null, "ludi-kb", "blog", kb);
            assertEquals(1, first.scanned());
            assertEquals(1, first.uploaded());
            assertEquals(0, first.skippedUnchanged());
            assertEquals(1, upsertCount.get());

            RagSyncCli.PushSummary second = cli.pushDirectory(url, null, "ludi-kb", "blog", kb);
            assertEquals(1, second.scanned());
            assertEquals(0, second.uploaded());
            assertEquals(1, second.skippedUnchanged());
            assertEquals(1, upsertCount.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Export writes Git-friendly bundle and Apply recreates profile idempotently")
    void exportAndApplyRoundTrip(@TempDir Path tempDir) throws Exception {
        AtomicInteger putCount = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/v1/rag/assistant-profiles/twin-ludi", exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                byte[] resp = """
                        {"profileKey":"twin-ludi","displayName":"Ludi Twin","systemPrompt":"You are Ludi","pinnedDocuments":[{"documentId":1}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, resp.length);
                exchange.getResponseBody().write(resp);
            } else {
                putCount.incrementAndGet();
                byte[] resp = "{\"profileKey\":\"twin-ludi\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, resp.length);
                exchange.getResponseBody().write(resp);
            }
            exchange.close();
        });
        server.createContext("/api/v1/rag/assistant-profiles", exchange -> {
            // Simulate already exists (409) to verify idempotent PUT fallback
            exchange.sendResponseHeaders(409, -1);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://localhost:" + server.getAddress().getPort();
            RagSyncCli cli = new RagSyncCli();
            Path bundle = tempDir.resolve("bundle");

            RagSyncCli.ExportSummary summary = cli.exportProfile(url, null, "twin-ludi", bundle);
            assertEquals("twin-ludi", summary.profileKey());
            assertEquals(1, summary.pinnedCount());
            assertTrue(Files.isRegularFile(bundle.resolve("profile.json")));
            assertTrue(Files.isRegularFile(bundle.resolve("manifest.json")));

            cli.applyBundle(url, null, bundle);
            assertEquals(1, putCount.get());
        } finally {
            server.stop(0);
        }
    }
}
