package com.springairag.core.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.enums.ChatMode;
import com.springairag.core.config.ChatModelRouter;
import com.springairag.core.config.RagProperties;
import com.springairag.core.diagnostics.RetrievalDiagnosticsService;
import com.springairag.core.diagnostics.RetrievalTraceSession;
import com.springairag.core.extension.DomainExtensionRegistry;
import com.springairag.core.extension.PromptCustomizerChain;
import com.springairag.core.properties.MultiModelProperties;
import com.springairag.core.rag.KnowledgeSearchTool;
import com.springairag.core.rag.RetrievalDocumentMapper;
import com.springairag.core.repository.RagChatHistoryRepository;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.tenant.TenantContext;
import com.springairag.core.tenant.TenantMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 流式持久化回调必须把请求线程的 TenantContext 传播到 boundedElastic 工作线程，
 * 并在回调结束后清理线程原值，不能把租户上下文泄漏进线程池。
 */
class ChatExecutionServiceStreamTenantContextTest {

    private static final String TENANT = "tenant-stream-e2e";

    private ChatExecutionService service;
    private ChatSessionCoordinator sessionCoordinator;
    private RetrievalDiagnosticsService diagnosticsService;
    private RetrievalTraceSession traceSession;
    private ChatModelRouter.ChatModelCandidate candidate;

    @BeforeEach
    void setUp() {
        ChatModelRouter modelRouter = mock(ChatModelRouter.class);
        ModeAwareChatClientFactory clientFactory = mock(ModeAwareChatClientFactory.class);
        RagChatHistoryRepository historyRepository = mock(RagChatHistoryRepository.class);
        when(historyRepository.findBySessionId(anyString(), any(Integer.class)))
                .thenReturn(List.of());
        PromptCustomizerChain promptCustomizers = mock(PromptCustomizerChain.class);
        when(promptCustomizers.hasCustomizers()).thenReturn(false);
        sessionCoordinator = mock(ChatSessionCoordinator.class);
        traceSession = mock(RetrievalTraceSession.class);
        when(traceSession.traceId()).thenReturn(UUID.randomUUID());

        service = new ChatExecutionService(
                modelRouter,
                clientFactory,
                mock(KnowledgeSearchTool.class),
                historyRepository,
                null,
                mock(DomainExtensionRegistry.class),
                promptCustomizers,
                mock(RetrievalDocumentMapper.class),
                new ObjectMapper(),
                new RagProperties(),
                null,
                null,
                sessionCoordinator,
                null);

        ChatSessionCoordinator.LeaseHandle lease =
                mock(ChatSessionCoordinator.LeaseHandle.class);
        when(lease.deadline()).thenReturn(Instant.now().plusSeconds(30));
        when(sessionCoordinator.acquire(any(), eq(true))).thenReturn(lease);
        diagnosticsService = mock(RetrievalDiagnosticsService.class);
        when(diagnosticsService.isEnabled()).thenReturn(true);

        candidate = new ChatModelRouter.ChatModelCandidate(
                "candidate-1", mock(ChatModel.class),
                new MultiModelProperties.ModelCapabilities(true, false));
        when(modelRouter.orderedCandidateDescriptors(isNull()))
                .thenReturn(List.of(candidate));
        stubStream(clientFactory, candidate);
    }

    @SuppressWarnings("unchecked")
    private void stubStream(ModeAwareChatClientFactory factory,
                            ChatModelRouter.ChatModelCandidate candidate) {
        ChatClient client = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec spec =
                mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.StreamResponseSpec stream =
                mock(ChatClient.StreamResponseSpec.class);
        when(client.prompt()).thenReturn(spec);
        when(spec.system(anyString())).thenReturn(spec);
        when(spec.user(anyString())).thenReturn(spec);
        when(spec.messages(anyList())).thenReturn(spec);
        when(spec.advisors(any(Consumer.class))).thenReturn(spec);
        when(spec.options(any(ToolCallingChatOptions.class))).thenReturn(spec);
        when(spec.stream()).thenReturn(stream);

        ChatClientResponse response = new ChatClientResponse(
                new ChatResponse(
                        List.of(new Generation(new AssistantMessage("answer"))),
                        ChatResponseMetadata.builder().build()),
                Map.of());
        when(stream.chatClientResponse()).thenReturn(
                Flux.defer(() -> Flux.just(response))
                        .subscribeOn(Schedulers.boundedElastic()));
        AuthorizedRetrievalContext context = new AuthorizedRetrievalContext(
                RetrievalScope.unscoped(),
                new RetrievalOptions(5, 0.25, true, true, 0.55, 0.45),
                new RetrievalTraceCollector(), "session-1", ChatPrincipal.local());
        when(factory.create(any(), same(candidate), anyList()))
                .thenReturn(new ModeAwareChatClientFactory.Attempt(
                        client, candidate, context, null));
    }

    private ChatCommand command() {
        ChatPrincipal principal = ChatPrincipal.local();
        return new ChatCommand(
                "question", "session-1", principal,
                principal.memoryConversationId("session-1"),
                ChatMode.PLAIN, MemoryMode.SERVER, null, null,
                RetrievalScope.unscoped(),
                new RetrievalOptions(5, 0.25, true, true, 0.55, 0.45),
                Map.of()).withExecutionBudget(
                        new ChatExecutionBudget(
                                Instant.now().plusSeconds(30),
                                4, 8, 2, 4, 2, 20_000))
                .withTraceSession(traceSession);
    }

    @Test
    void streamPropagatesTenantToAsyncPersistenceAndClearsWorkerThread()
            throws Exception {
        service.setDiagnosticsService(diagnosticsService);

        List<String> commitTenants = new CopyOnWriteArrayList<>();
        List<String> releaseTenants = new CopyOnWriteArrayList<>();
        List<String> persistTenants = new CopyOnWriteArrayList<>();
        AtomicReference<TenantContext> afterStream = new AtomicReference<>();
        doAnswer(invocation -> {
            commitTenants.add(TenantContext.currentTenantId());
            return null;
        }).when(sessionCoordinator).commit(any(), any(), any(), anyList(), any());
        doAnswer(invocation -> {
            releaseTenants.add(TenantContext.currentTenantId());
            return null;
        }).when(sessionCoordinator).release(any());
        doAnswer(invocation -> {
            persistTenants.add(TenantContext.currentTenantId());
            return null;
        }).when(diagnosticsService).persist(any());

        TenantContext.set(new TenantContext(
                TENANT, "principal-1", TenantMode.STRICT));
        try {
            // stream() 在请求线程捕获上下文，订阅被调度到 boundedElastic 工作线程。
            List<ChatEvent> events = service.stream(command())
                    .doAfterTerminate(() ->
                            afterStream.set(TenantContext.current()))
                    .collectList()
                    .block(Duration.ofSeconds(10));
            assertNotNull(events);
            assertFalse(events.isEmpty());
        } finally {
            TenantContext.clear();
        }

        assertTrue(commitTenants.contains(TENANT),
                "commit must observe the captured tenant: " + commitTenants);
        assertTrue(persistTenants.contains(TENANT),
                "persistDiagnostics must observe the captured tenant: " + persistTenants);
        assertTrue(releaseTenants.contains(TENANT),
                "release must observe the captured tenant: " + releaseTenants);
        assertNull(afterStream.get(),
                "worker thread must not leak TenantContext after the stream finishes");
    }

    @Test
    void streamWithoutRequestTenantDoesNotFabricateContext() {
        service.setDiagnosticsService(diagnosticsService);
        AtomicReference<TenantContext> atCommit = new AtomicReference<>();
        doAnswer(invocation -> {
            atCommit.set(TenantContext.current());
            return null;
        }).when(sessionCoordinator).commit(any(), any(), any(), anyList(), any());

        TenantContext.clear();
        List<ChatEvent> events = service.stream(command())
                .subscribeOn(Schedulers.boundedElastic())
                .collectList()
                .block(Duration.ofSeconds(10));

        assertNotNull(events);
        assertNull(atCommit.get(),
                "no request snapshot means no fabricated TenantContext on the worker");
    }
}
