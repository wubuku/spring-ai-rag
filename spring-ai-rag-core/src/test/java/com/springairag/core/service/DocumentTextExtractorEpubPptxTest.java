package com.springairag.core.service;

import com.springairag.core.exception.DocumentExtractionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("DocumentTextExtractor EPUB & PPTX Deterministic Tests")
class DocumentTextExtractorEpubPptxTest {

    @Test
    @DisplayName("EPUB extracts Chinese chapters in spine order with Markdown headings")
    void extractsChineseEpubInSpineOrder() throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("META-INF/container.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """);
        files.put("OEBPS/content.opf", """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <manifest>
                    <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
                """);
        files.put("OEBPS/text/ch1.xhtml", """
                <html><body><h1>第一章 数字分身设计</h1><p>知识边界必须清晰。</p><script>alert(1)</script></body></html>
                """);
        files.put("OEBPS/text/ch2.xhtml", """
                <html><body><h2>第二章 多代理协作</h2><ul><li>智囊模式</li><li>外挂记忆</li></ul></body></html>
                """);

        DocumentTextExtractor.ExtractedDocument extracted =
                DocumentTextExtractor.extract("digital-twin.epub", zip(files));

        assertEquals(DocumentTextExtractor.Format.EPUB, extracted.format());
        assertEquals("digital-twin", extracted.title());
        assertTrue(extracted.text().contains("# 第一章 数字分身设计"));
        assertTrue(extracted.text().contains("知识边界必须清晰。"));
        assertTrue(extracted.text().contains("## 第二章 多代理协作"));
        assertTrue(extracted.text().contains("- 智囊模式"));
        assertTrue(extracted.text().indexOf("第一章") < extracted.text().indexOf("第二章"));
        assertTrue(!extracted.text().contains("alert(1)"));
    }

    @Test
    @DisplayName("PPTX extracts slides in numeric order along with speaker notes")
    void extractsPptxSlidesAndNotesInOrder() throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("ppt/slides/slide2.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody>
                    <a:p><a:r><a:t>架构演进路线</a:t></a:r></a:p>
                  </p:txBody></p:sp></p:spTree></p:cSld>
                </p:sld>
                """);
        files.put("ppt/slides/slide1.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody>
                    <a:p><a:r><a:t>Spring AI RAG 概览</a:t></a:r></a:p>
                  </p:txBody></p:sp></p:spTree></p:cSld>
                </p:sld>
                """);
        files.put("ppt/notesSlides/notesSlide1.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <p:notes xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                         xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody>
                    <a:p><a:r><a:t>强调向后兼容零破坏</a:t></a:r></a:p>
                  </p:txBody></p:sp></p:spTree></p:cSld>
                </p:notes>
                """);

        DocumentTextExtractor.ExtractedDocument extracted =
                DocumentTextExtractor.extract("deck.pptx", zip(files));

        assertEquals(DocumentTextExtractor.Format.PPTX, extracted.format());
        assertTrue(extracted.text().contains("## Slide 1"));
        assertTrue(extracted.text().contains("Spring AI RAG 概览"));
        assertTrue(extracted.text().contains("### Notes"));
        assertTrue(extracted.text().contains("强调向后兼容零破坏"));
        assertTrue(extracted.text().contains("## Slide 2"));
        assertTrue(extracted.text().indexOf("## Slide 1") < extracted.text().indexOf("## Slide 2"));
    }

    @Test
    @DisplayName("Fake EPUB/PPTX extensions fail fast with FILE_TYPE_MISMATCH")
    void fakeExtensionsFailFast() {
        byte[] plain = "not a zip archive".getBytes(StandardCharsets.UTF_8);
        DocumentExtractionException epubErr = assertThrows(DocumentExtractionException.class,
                () -> DocumentTextExtractor.extract("fake.epub", plain));
        assertEquals(DocumentExtractionException.Reason.FILE_TYPE_MISMATCH, epubErr.getReason());

        DocumentExtractionException pptxErr = assertThrows(DocumentExtractionException.class,
                () -> DocumentTextExtractor.extract("fake.pptx", plain));
        assertEquals(DocumentExtractionException.Reason.FILE_TYPE_MISMATCH, pptxErr.getReason());
    }

    @Test
    @DisplayName("XXE payloads in EPUB container.xml are blocked")
    void xxeInEpubIsBlocked() throws Exception {
        Map<String, String> files = Map.of(
                "META-INF/container.xml",
                "<?xml version=\"1.0\"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]><container>&xxe;</container>"
        );
        DocumentExtractionException err = assertThrows(DocumentExtractionException.class,
                () -> DocumentTextExtractor.extract("xxe.epub", zip(files)));
        assertEquals(DocumentExtractionException.Reason.CONVERSION_FAILED, err.getReason());
    }

    private static byte[] zip(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(entry.getKey()));
                zos.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
