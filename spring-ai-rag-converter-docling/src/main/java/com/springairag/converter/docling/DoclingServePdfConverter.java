package com.springairag.converter.docling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.service.pdf.PdfConverter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 可选 Docling Serve HTTP 转换器插件（WP5b）。
 *
 * <p>默认关闭（{@code rag.pdf.converters.docling-serve.enabled=false}）；
 * 通过常驻 HTTP 容器对接 {@code docling-serve}，不把 Python 或模型运行时引入核心 JVM。</p>
 */
@Component
@Order(15)
@ConditionalOnProperty(
        prefix = "rag.pdf.converters.docling-serve",
        name = "enabled",
        havingValue = "true")
public class DoclingServePdfConverter implements PdfConverter {

    private static final Logger log = LoggerFactory.getLogger(DoclingServePdfConverter.class);

    private final String baseUrl;
    private final Duration timeout;
    private final boolean ocrEnabled;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public DoclingServePdfConverter(
            @Value("${rag.pdf.converters.docling-serve.base-url:}") String baseUrl,
            @Value("${rag.pdf.converters.docling-serve.timeout-seconds:180}") long timeoutSeconds,
            @Value("${rag.pdf.converters.docling-serve.ocr-enabled:true}") boolean ocrEnabled,
            ObjectMapper objectMapper) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.timeout = Duration.ofSeconds(Math.max(5, timeoutSeconds));
        this.ocrEnabled = ocrEnabled;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public boolean convert(Path pdfPath, Path outputDir) {
        if (!isAvailable() || pdfPath == null || !Files.isRegularFile(pdfPath)) {
            return false;
        }
        String fileName = pdfPath.getFileName().toString();
        String baseName = fileName.endsWith(".pdf")
                ? fileName.substring(0, fileName.length() - 4)
                : fileName;
        Path targetDir = outputDir.resolve(baseName);
        Path targetMd = targetDir.resolve(baseName + ".md");

        try {
            byte[] pdfBytes = Files.readAllBytes(pdfPath);
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("kind", "file");
            source.put("filename", fileName);
            source.put("base64_string", Base64.getEncoder().encodeToString(pdfBytes));

            Map<String, Object> options = new LinkedHashMap<>();
            options.put("to_formats", List.of("md"));
            options.put("do_ocr", ocrEnabled);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sources", List.of(source));
            payload.put("options", options);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/v1/convert/source"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Docling Serve returned HTTP {} for {}", response.statusCode(), fileName);
                return false;
            }
            JsonNode root = objectMapper.readTree(response.body());
            String markdown = root.path("document").path("md_content").asText("");
            if (markdown.isBlank()) {
                markdown = root.path("md_content").asText("");
            }
            if (markdown.isBlank()) {
                return false;
            }
            Files.createDirectories(targetDir);
            Files.writeString(targetMd, markdown.strip(), StandardCharsets.UTF_8);
            return true;
        } catch (Exception e) {
            log.warn("DoclingServePdfConverter failed for {}: {}", fileName, e.getMessage());
            return false;
        }
    }

    @Override
    public boolean isAvailable() {
        return !baseUrl.isBlank();
    }

    @Override
    public String getName() {
        return "docling-serve";
    }
}
