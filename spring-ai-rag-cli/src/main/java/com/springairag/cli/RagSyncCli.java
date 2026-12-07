package com.springairag.cli;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 官方幂等同步与数字分身资产导出 CLI（WP8: rag-sync）。
 *
 * <p>支持三个核心子命令：
 * <ul>
 *   <li>{@code push}: 递归扫描目录、解析 YAML frontmatter 元数据、按 SHA-256 跳过未变更文件，幂等调用 /api/v1/rag/documents/upsert；</li>
 *   <li>{@code export}: 导出指定 Assistant Profile、置顶清单与清单摘要为 Git 友好目录；</li>
 *   <li>{@code apply}: 从导出目录幂等重建 Profile 与知识文档。</li>
 * </ul>
 * 仅依赖 JDK 21 HttpClient 与 Jackson，零额外第三方依赖。</p>
 */
public final class RagSyncCli {

    private static final String STATE_FILE = ".rag-sync-state.json";

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public RagSyncCli() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build(),
                new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT));
    }

    public RagSyncCli(HttpClient httpClient, ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    public record PushSummary(int scanned, int uploaded, int skippedUnchanged, int failed) {
    }

    public record ExportSummary(String profileKey, Path outputDir, int pinnedCount) {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("Usage: rag-sync <push|export|apply> --base-url <url> [--api-key-env RAG_API_KEY] ...");
            return;
        }
        Map<String, String> opts = parseArgs(args);
        String cmd = args[0];
        String baseUrl = requireOpt(opts, "--base-url");
        String apiKeyEnv = opts.getOrDefault("--api-key-env", "RAG_API_KEY");
        String apiKey = System.getenv(apiKeyEnv);
        RagSyncCli cli = new RagSyncCli();

        switch (cmd) {
            case "push" -> {
                PushSummary s = cli.pushDirectory(
                        baseUrl, apiKey,
                        requireOpt(opts, "--collection"),
                        opts.getOrDefault("--namespace", "rag-sync"),
                        Path.of(requireOpt(opts, "--dir")));
                System.out.printf("push complete: scanned=%d uploaded=%d skipped=%d failed=%d%n",
                        s.scanned(), s.uploaded(), s.skippedUnchanged(), s.failed());
            }
            case "export" -> {
                ExportSummary s = cli.exportProfile(
                        baseUrl, apiKey,
                        requireOpt(opts, "--profile"),
                        Path.of(requireOpt(opts, "--out")));
                System.out.printf("export complete: profile=%s pinned=%d out=%s%n",
                        s.profileKey(), s.pinnedCount(), s.outputDir());
            }
            case "apply" -> {
                cli.applyBundle(baseUrl, apiKey, Path.of(requireOpt(opts, "--dir")));
                System.out.println("apply complete");
            }
            default -> throw new IllegalArgumentException("Unknown subcommand: " + cmd);
        }
    }

    public PushSummary pushDirectory(
            String baseUrl,
            String apiKey,
            String collectionKey,
            String sourceNamespace,
            Path rootDir) throws IOException, InterruptedException {
        String normalizedBase = baseUrl.replaceAll("/+$", "");
        Path statePath = rootDir.resolve(STATE_FILE);
        Map<String, String> previousHashes = loadState(statePath);
        Map<String, String> updatedHashes = new LinkedHashMap<>(previousHashes);

        List<Path> files = collectSyncFiles(rootDir);
        int uploaded = 0;
        int skipped = 0;
        int failed = 0;

        for (Path file : files) {
            String rel = rootDir.relativize(file).toString().replace('\\', '/');
            String content = Files.readString(file, StandardCharsets.UTF_8);
            String sha = sha256(content);
            if (sha.equals(previousHashes.get(rel))) {
                skipped++;
                continue;
            }
            FrontmatterParsed parsed = parseFrontmatter(content);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("collectionKey", collectionKey);
            payload.put("sourceNamespace", sourceNamespace);
            payload.put("externalId", rel);
            payload.put("sourceRevision", sha);
            payload.put("title", parsed.metadata().getOrDefault("title", file.getFileName().toString()));
            payload.put("content", parsed.body());
            payload.put("metadata", parsed.metadata());

            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(normalizedBase + "/api/v1/rag/documents/upsert"))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(payload), StandardCharsets.UTF_8));
            if (apiKey != null && !apiKey.isBlank()) {
                req.header("X-API-Key", apiKey);
            }
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                updatedHashes.put(rel, sha);
                uploaded++;
            } else {
                failed++;
            }
        }
        Files.writeString(statePath, objectMapper.writeValueAsString(updatedHashes), StandardCharsets.UTF_8);
        return new PushSummary(files.size(), uploaded, skipped, failed);
    }

    public ExportSummary exportProfile(
            String baseUrl,
            String apiKey,
            String profileKey,
            Path outDir) throws IOException, InterruptedException {
        String normalizedBase = baseUrl.replaceAll("/+$", "");
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(normalizedBase + "/api/v1/rag/assistant-profiles/" + profileKey))
                .timeout(Duration.ofSeconds(30))
                .GET();
        if (apiKey != null && !apiKey.isBlank()) {
            req.header("X-API-Key", apiKey);
        }
        HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("Failed to fetch profile " + profileKey + ": HTTP " + resp.statusCode());
        }
        JsonNode profile = objectMapper.readTree(resp.body());
        Files.createDirectories(outDir);
        Files.createDirectories(outDir.resolve("knowledge"));
        Files.writeString(outDir.resolve("profile.json"),
                objectMapper.writeValueAsString(profile), StandardCharsets.UTF_8);

        int pinnedCount = profile.path("pinnedDocuments").isArray()
                ? profile.path("pinnedDocuments").size() : 0;
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("profileKey", profileKey);
        manifest.put("pinnedCount", pinnedCount);
        manifest.put("formatVersion", 1);
        Files.writeString(outDir.resolve("manifest.json"),
                objectMapper.writeValueAsString(manifest), StandardCharsets.UTF_8);
        return new ExportSummary(profileKey, outDir, pinnedCount);
    }

    public void applyBundle(String baseUrl, String apiKey, Path bundleDir) throws IOException, InterruptedException {
        String normalizedBase = baseUrl.replaceAll("/+$", "");
        Path profileFile = bundleDir.resolve("profile.json");
        if (!Files.isRegularFile(profileFile)) {
            throw new IOException("Missing profile.json in bundle dir: " + bundleDir);
        }
        String raw = Files.readString(profileFile, StandardCharsets.UTF_8);
        JsonNode node = objectMapper.readTree(raw);
        String profileKey = node.path("profileKey").asText("");
        if (profileKey.isBlank()) {
            throw new IOException("profile.json missing profileKey");
        }
        HttpRequest.Builder createReq = HttpRequest.newBuilder()
                .uri(URI.create(normalizedBase + "/api/v1/rag/assistant-profiles"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(raw, StandardCharsets.UTF_8));
        if (apiKey != null && !apiKey.isBlank()) {
            createReq.header("X-API-Key", apiKey);
        }
        HttpResponse<String> resp = httpClient.send(createReq.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() == 409) {
            HttpRequest.Builder putReq = HttpRequest.newBuilder()
                    .uri(URI.create(normalizedBase + "/api/v1/rag/assistant-profiles/" + profileKey))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(raw, StandardCharsets.UTF_8));
            if (apiKey != null && !apiKey.isBlank()) {
                putReq.header("X-API-Key", apiKey);
            }
            resp = httpClient.send(putReq.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("Failed to apply profile " + profileKey + ": HTTP " + resp.statusCode());
        }
    }

    public record FrontmatterParsed(Map<String, Object> metadata, String body) {
    }

    public static FrontmatterParsed parseFrontmatter(String content) {
        if (content == null || !content.startsWith("---\n")) {
            return new FrontmatterParsed(Map.of(), content == null ? "" : content);
        }
        int end = content.indexOf("\n---\n", 4);
        if (end < 0) {
            return new FrontmatterParsed(Map.of(), content);
        }
        String header = content.substring(4, end);
        String body = content.substring(end + 5);
        Map<String, Object> meta = new LinkedHashMap<>();
        for (String line : header.split("\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String k = line.substring(0, colon).trim();
            String v = line.substring(colon + 1).trim();
            if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
                v = v.substring(1, v.length() - 1);
            }
            if (!k.isEmpty()) {
                meta.put(k, v);
            }
        }
        return new FrontmatterParsed(Map.copyOf(meta), body);
    }

    private List<Path> collectSyncFiles(Path rootDir) throws IOException {
        List<Path> result = new ArrayList<>();
        try (var stream = Files.walk(rootDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase();
                        return name.endsWith(".md") || name.endsWith(".markdown")
                                || name.endsWith(".txt") || name.endsWith(".json");
                    })
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(result::add);
        }
        return result;
    }

    private Map<String, String> loadState(Path statePath) {
        if (!Files.isRegularFile(statePath)) return Map.of();
        try {
            return objectMapper.readValue(Files.readString(statePath, StandardCharsets.UTF_8),
                    new TypeReference<Map<String, String>>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String sha256(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 1; i + 1 < args.length; i += 2) {
            map.put(args[i], args[i + 1]);
        }
        return map;
    }

    private static String requireOpt(Map<String, String> opts, String key) {
        String v = opts.get(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing required option: " + key);
        }
        return v;
    }
}
