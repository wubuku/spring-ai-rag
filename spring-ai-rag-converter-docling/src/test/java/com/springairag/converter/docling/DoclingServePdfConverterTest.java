package com.springairag.converter.docling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("DoclingServePdfConverter Integration Tests")
class DoclingServePdfConverterTest {

    @Test
    @DisplayName("Converts PDF via docling-serve HTTP endpoint and writes Markdown output")
    void convertsViaDoclingServeHttp(@TempDir Path tempDir) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/convert/source", exchange -> {
            byte[] resp = """
                    {"document":{"md_content":"# 扫描书籍标题\\n\\n复杂表格与公式正文"}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        try {
            Path pdf = tempDir.resolve("report.pdf");
            Files.writeString(pdf, "%PDF-1.4 dummy", StandardCharsets.UTF_8);
            Path out = tempDir.resolve("out");

            String url = "http://localhost:" + server.getAddress().getPort();
            DoclingServePdfConverter converter = new DoclingServePdfConverter(url, 30, true, new ObjectMapper());
            assertTrue(converter.isAvailable());
            assertTrue(converter.convert(pdf, out));
            String md = Files.readString(out.resolve("report").resolve("report.md"), StandardCharsets.UTF_8);
            assertTrue(md.contains("# 扫描书籍标题"));
            assertTrue(md.contains("复杂表格与公式正文"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Unavailable when baseUrl is blank (fail-closed)")
    void unavailableWhenBlankBaseUrl() {
        DoclingServePdfConverter converter = new DoclingServePdfConverter("", 30, true, new ObjectMapper());
        assertFalse(converter.isAvailable());
    }
}
