package com.springairag.core.service.pdf;

import com.springairag.core.properties.RagPdfProperties;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 纯 Java、零 Python 运维的多模态模型（VLM）扫描版 PDF 转 Markdown 转换器（WP5a）。
 *
 * <p>默认关闭（{@code rag.pdf.converters.vlm-ocr.enabled=false}）；启用后通过 PDFBox 将页面渲染为
 * PNG 并按有界并发度调用可插拔 {@link PageTranscriber}，把扫描页直接转写为结构化 Markdown。</p>
 */
@Component
@Order(20)
@ConditionalOnProperty(
        prefix = "rag.pdf.converters.vlm-ocr",
        name = "enabled",
        havingValue = "true")
public class VlmOcrPdfConverter implements PdfConverter {

    private static final Logger log = LoggerFactory.getLogger(VlmOcrPdfConverter.class);

    @FunctionalInterface
    public interface PageTranscriber {
        String transcribePage(int pageNumber, byte[] pngBytes, String base64Png);
    }

    private final RagPdfProperties pdfProperties;
    private final PageTranscriber transcriber;
    private final int renderDpi;
    private final int maxConcurrency;
    private final int maxPagesPerJob;
    private final long perPageTimeoutSeconds;

    @Autowired
    public VlmOcrPdfConverter(
            RagPdfProperties pdfProperties,
            @Autowired(required = false) PageTranscriber transcriber) {
        this(pdfProperties, transcriber, 150, 4, pdfProperties.getMaxPages(), 45);
    }

    public VlmOcrPdfConverter(
            RagPdfProperties pdfProperties,
            PageTranscriber transcriber,
            int renderDpi,
            int maxConcurrency,
            int maxPagesPerJob,
            long perPageTimeoutSeconds) {
        this.pdfProperties = pdfProperties;
        this.transcriber = transcriber;
        this.renderDpi = Math.max(72, Math.min(300, renderDpi));
        this.maxConcurrency = Math.max(1, Math.min(16, maxConcurrency));
        this.maxPagesPerJob = Math.max(1, maxPagesPerJob);
        this.perPageTimeoutSeconds = Math.max(5, perPageTimeoutSeconds);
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

        try (PDDocument document = Loader.loadPDF(pdfPath.toFile())) {
            if (document.isEncrypted()) {
                log.warn("VlmOcrPdfConverter skipping encrypted PDF: {}", fileName);
                return false;
            }
            int pageCount = document.getNumberOfPages();
            if (pageCount <= 0 || pageCount > maxPagesPerJob) {
                log.warn("VlmOcrPdfConverter page count {} out of bounds [1..{}] for {}",
                        pageCount, maxPagesPerJob, fileName);
                return false;
            }
            PDFRenderer renderer = new PDFRenderer(document);
            List<byte[]> renderedPages = new ArrayList<>(pageCount);
            for (int page = 0; page < pageCount; page++) {
                BufferedImage image = renderer.renderImageWithDPI(page, renderDpi, ImageType.RGB);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                ImageIO.write(image, "png", baos);
                renderedPages.add(baos.toByteArray());
            }

            ExecutorService pool = Executors.newFixedThreadPool(Math.min(maxConcurrency, pageCount));
            try {
                List<Future<String>> futures = new ArrayList<>(pageCount);
                for (int i = 0; i < pageCount; i++) {
                    final int pageNum = i + 1;
                    final byte[] png = renderedPages.get(i);
                    Callable<String> task = () -> transcriber.transcribePage(
                            pageNum, png, Base64.getEncoder().encodeToString(png));
                    futures.add(pool.submit(task));
                }
                StringBuilder md = new StringBuilder();
                for (int i = 0; i < futures.size(); i++) {
                    String pageText = futures.get(i).get(perPageTimeoutSeconds, TimeUnit.SECONDS);
                    if (pageText != null && !pageText.isBlank()) {
                        if (!md.isEmpty()) md.append("\n\n");
                        md.append("<!-- page ").append(i + 1).append(" -->\n")
                                .append(pageText.strip());
                    }
                }
                String finalContent = md.toString().strip();
                if (finalContent.isBlank()) {
                    return false;
                }
                Files.createDirectories(targetDir);
                Files.writeString(targetMd, finalContent, StandardCharsets.UTF_8);
                return true;
            } finally {
                pool.shutdownNow();
            }
        } catch (Exception e) {
            log.warn("VlmOcrPdfConverter failed for {}: {}", fileName, e.getMessage());
            return false;
        }
    }

    @Override
    public boolean isAvailable() {
        return transcriber != null;
    }

    @Override
    public String getName() {
        return "vlm-ocr";
    }
}
