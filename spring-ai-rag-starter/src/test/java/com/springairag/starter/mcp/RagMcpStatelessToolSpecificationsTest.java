package com.springairag.starter.mcp;

import com.springairag.core.mcp.RagMcpServerConfiguration;
import com.springairag.core.mcp.RagMcpTools;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** STATELESS 传输下工具规格 1:1 适配契约。 */
class RagMcpStatelessToolSpecificationsTest {

    @Test
    void adaptsEveryStatefulToolIntoStatelessSpecification() {
        RagMcpTools tools = mock(RagMcpTools.class);
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("rag_search_knowledge")
                .description("test tool")
                .inputSchema(new McpSchema.JsonSchema(
                        "object", Map.of(), List.of(), false, null, null))
                .build();
        McpServerFeatures.SyncToolSpecification stateful =
                new McpServerFeatures.SyncToolSpecification(
                        tool, (exchange, arguments) ->
                        new McpSchema.CallToolResult("ok", false));
        when(tools.specifications()).thenReturn(List.of(stateful));

        List<McpStatelessServerFeatures.SyncToolSpecification> stateless =
                new RagMcpServerConfiguration().ragMcpStatelessToolSpecifications(tools);

        assertEquals(1, stateless.size());
        assertEquals("rag_search_knowledge", stateless.get(0).tool().name());
        McpSchema.CallToolResult result = stateless.get(0).callHandler().apply(
                null, new McpSchema.CallToolRequest("rag_search_knowledge", Map.of()));
        assertNotNull(result);
        assertFalse(result.isError());
        assertTrue(result.toString().contains("ok"));
    }
}
