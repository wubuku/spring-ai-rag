package com.springairag.core.service.pdf;

import com.springairag.core.properties.RagPdfProperties;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("VlmOcrPdfConverter Unit Tests")
class VlmOcrPdfConverterTest {

    @Test
    @DisplayName("Renders scanned PDF pages and writes combined Markdown via PageTranscriber")
    void convertsScannedPdfPagesToMarkdown(@TempDir Path tempDir) throws Exception {
        Path pdf = tempDir.resolve("scanned-book.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.save(pdf.toFile());
        }
        Path outDir = tempDir.resolve("out");

        VlmOcrPdfConverter converter = new VlmOcrPdfConverter(
                new RagPdfProperties(),
                (pageNum, png, b64) -> {
                    assertTrue(png.length > 0);
                    assertFalse(b64.isBlank());
                    return "## 第 " + pageNum + " 页\n扫描正文内容 " + pageNum;
                },
                96, 2, 10, 15);

        assertTrue(converter.isAvailable());
        assertTrue(converter.convert(pdf, outDir));
        Path md = outDir.resolve("scanned-book").resolve("scanned-book.md");
        assertTrue(Files.isRegularFile(md));
        String content = Files.readString(md, StandardCharsets.UTF_8);
        assertTrue(content.contains("<!-- page 1 -->"));
        assertTrue(content.contains("扫描正文内容 1"));
        assertTrue(content.contains("<!-- page 2 -->"));
        assertTrue(content.contains("扫描正文内容 2"));
    }

    @Test
    @DisplayName("Rejects PDF exceeding maxPagesPerJob bound")
    void rejectsPdfExceedingPageBound(@TempDir Path tempDir) throws Exception {
        Path pdf = tempDir.resolve("too-many.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.save(pdf.toFile());
        }
        VlmOcrPdfConverter converter = new VlmOcrPdfConverter(
                new RagPdfProperties(),
                (pageNum, png, b64) -> "text",
                96, 2, 2, 15);

        assertFalse(converter.convert(pdf, tempDir.resolve("out")));
    }

    @Test
    @DisplayName("Unavailable when no PageTranscriber bean is configured")
    void unavailableWithoutTranscriber() {
        VlmOcrPdfConverter converter = new VlmOcrPdfConverter(new RagPdfProperties(), null);
        assertFalse(converter.isAvailable());
    }
}
