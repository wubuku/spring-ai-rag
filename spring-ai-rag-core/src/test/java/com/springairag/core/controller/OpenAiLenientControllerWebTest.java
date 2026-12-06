package com.springairag.core.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.dto.ChatResponse;
import com.springairag.api.enums.ChatMode;
import com.springairag.core.chat.ChatCommand;
import com.springairag.core.chat.ChatEvent;
import com.springairag.core.chat.ChatExecutionResult;
import com.springairag.core.chat.ChatExecutionService;
import com.springairag.core.chat.ChatPrincipal;
import com.springairag.core.chat.ChatTurnOperation;
import com.springairag.core.chat.ChatTurnOperationService;
import com.springairag.core.chat.MemoryMode;
import com.springairag.core.openai.OpenAiChatRequestMapper;
import com.springairag.core.openai.OpenAiModelAliasRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

/**
 * LENIENT 的 HTTP 契约：忽略参数响应头、流式 usage chunk 与 STRICT 零差异。
 */
class OpenAiLenientControllerWebTest {

    private ChatExecutionService executionService;
    private OpenAiChatRequestMapper requestMapper;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        executionService = mock(ChatExecutionService.class);
        requestMapper = mock(OpenAiChatRequestMapper.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new OpenAiCompatibilityController(
                                mock(OpenAiModelAliasRegistry.class),
                                requestMapper,
                                executionService,
                                new ObjectMapper()))
                .build();
    }

    private ChatCommand command(boolean stream) {
        ChatPrincipal principal = ChatPrincipal.local();
        return new ChatCommand(
                "hi", "session-1", principal,
                principal.memoryConversationId("session-1"),
                ChatMode.PLAIN, MemoryMode.SERVER, null, null,
                null, null, Map.of(),
                List.of(), List.of(), null, null, null);
    }

    private void stubStream(boolean includeUsage, List<String> ignored) {
        ChatCommand command = command(true);
        when(requestMapper.validateDeclaration(any(), any())).thenReturn(
                new OpenAiChatRequestMapper.Declaration(
                        "hi", List.of(), null, ignored, includeUsage));
        when(requestMapper.map(any(), any())).thenReturn(
                new OpenAiChatRequestMapper.MappedRequest("rag-default", true, command));
        when(executionService.stream(command)).thenReturn(Flux.just(
                new ChatEvent.ContentDelta("hello"),
                new ChatEvent.Completed("trace", "session-1", null, null,
                        ChatMode.PLAIN,
                        Map.of("promptTokens", 3, "completionTokens", 7,
                                "totalTokens", 10),
                        "STOP", List.of(), Map.of())));
    }

    private MvcResult streamPost() throws Exception {
        MvcResult started = mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"rag-default","stream":true,
                                 "stream_options":{"include_usage":true},
                                 "messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        started.getAsyncResult(10_000);
        return mockMvc.perform(asyncDispatch(started)).andReturn();
    }

    private static List<String> frames(String body) {
        List<String> result = new ArrayList<>();
        for (String frame : body.split("\n\n")) {
            for (String line : frame.lines().toList()) {
                if (line.startsWith("data:")) {
                    result.add(line.substring("data:".length()));
                }
            }
        }
        return result;
    }

    @Test
    void lenientStreamEmitsUsageChunkBeforeDoneAndIgnoredHeader()
            throws Exception {
        stubStream(true, List.of("seed", "temperature"));

        MvcResult result = streamPost();
        String header = result.getResponse().getHeader("X-RAG-Ignored-Parameters");
        assertEquals("seed,temperature", header);

        List<String> frames = frames(new String(
                result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
        assertEquals("[DONE]", frames.getLast());
        String usageFrame = frames.get(frames.size() - 2);
        assertTrue(usageFrame.contains("\"choices\":[]"), usageFrame);
        assertTrue(usageFrame.contains("\"prompt_tokens\":3"), usageFrame);
        assertTrue(usageFrame.contains("\"completion_tokens\":7"), usageFrame);
        assertTrue(usageFrame.contains("\"total_tokens\":10"), usageFrame);
        assertEquals(5, frames.size(), () -> "role/content/finish/usage/DONE: " + frames);
    }

    @Test
    void strictShapeHasNoUsageChunkAndNoIgnoredHeader() throws Exception {
        stubStream(false, List.of());

        MvcResult result = streamPost();
        assertEquals(null, result.getResponse().getHeader("X-RAG-Ignored-Parameters"));
        List<String> frames = frames(new String(
                result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
        assertEquals(4, frames.size(), () -> "role/content/finish/DONE: " + frames);
        assertFalse(frames.get(2).contains("\"usage\""));
    }

    @Test
    void nonStreamAlsoReportsIgnoredParameters() throws Exception {
        ChatCommand command = command(false);
        when(requestMapper.validateDeclaration(any(), any())).thenReturn(
                new OpenAiChatRequestMapper.Declaration(
                        "hi", List.of(), null, List.of("max_tokens", "user"), false));
        when(requestMapper.map(any(), any())).thenReturn(
                new OpenAiChatRequestMapper.MappedRequest("rag-default", false, command));
        when(executionService.execute(command)).thenReturn(
                new ChatExecutionResult("answer", "session-1", "trace-1", null,
                        null, ChatMode.PLAIN, List.of(), Map.of(), "STOP",
                        List.of(), Map.of("promptTokens", 1,
                        "completionTokens", 2, "totalTokens", 3)));

        MvcResult result = mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"rag-default",
                                 "messages":[{"role":"user","content":"hi"}]}
                                """))
                .andReturn();

        assertEquals("max_tokens,user",
                result.getResponse().getHeader("X-RAG-Ignored-Parameters"));
        assertTrue(new String(result.getResponse().getContentAsByteArray(),
                StandardCharsets.UTF_8).contains("\"answer\""));
    }

    @Test
    void lenientReplayKeepsIgnoredHeaderAndUsageChunk() throws Exception {
        ChatTurnOperationService turnOperationService =
                mock(ChatTurnOperationService.class);
        OpenAiCompatibilityController controller =
                new OpenAiCompatibilityController(
                        mock(OpenAiModelAliasRegistry.class),
                        requestMapper, executionService, new ObjectMapper());
        controller.setTurnOperationService(turnOperationService);
        MockMvc replayMvc =
                MockMvcBuilders.standaloneSetup(controller).build();

        when(requestMapper.validateDeclaration(any(), any())).thenReturn(
                new OpenAiChatRequestMapper.Declaration(
                        "hi", List.of(), null, List.of("seed"), true));
        UUID turnId = UUID.fromString("55555555-5555-5555-5555-555555555555");
        ChatTurnOperation operation = new ChatTurnOperation(
                1L, "db:1", "key-hash", "fp-hash", 1,
                "session-1", turnId,
                ChatTurnOperation.Transport.OPENAI_SSE,
                ChatTurnOperation.Status.SUCCEEDED,
                UUID.randomUUID(), Instant.now().plusSeconds(60),
                1, 1L, 1, "{}", null, null, null, null,
                Instant.now(), Instant.now(), null);
        ChatTurnOperationService.Prepared prepared =
                new ChatTurnOperationService.Prepared(
                        ChatPrincipal.local(), "key-hash", "fp-hash",
                        null, operation, true);
        when(turnOperationService.prepare(
                any(ChatPrincipal.class), anyList(), isNull()))
                .thenReturn(prepared);
        when(turnOperationService.inspectExisting(prepared))
                .thenReturn(new ChatTurnOperationService.Claim(operation, true));
        when(turnOperationService.replay(any())).thenReturn(
                ChatResponse.builder()
                        .answer("cached")
                        .usage(Map.of("promptTokens", 4,
                                "completionTokens", 5, "totalTokens", 9))
                        .build());

        MvcResult started = replayMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"rag-default","stream":true,
                                 "stream_options":{"include_usage":true},
                                 "messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        started.getAsyncResult(10_000);
        MvcResult result = replayMvc.perform(asyncDispatch(started)).andReturn();

        assertEquals("seed",
                result.getResponse().getHeader("X-RAG-Ignored-Parameters"));
        assertEquals("true",
                result.getResponse().getHeader("X-RAG-Idempotent-Replay"));
        List<String> frames = frames(new String(
                result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
        assertEquals("[DONE]", frames.getLast());
        assertTrue(frames.get(frames.size() - 2).contains("\"total_tokens\":9"));
    }
}
