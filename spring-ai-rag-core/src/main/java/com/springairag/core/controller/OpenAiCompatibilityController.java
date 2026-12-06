package com.springairag.core.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.openai.OpenAiChatCompletionChunk;
import com.springairag.api.openai.OpenAiChatCompletionRequest;
import com.springairag.api.openai.OpenAiChatCompletionResponse;
import com.springairag.api.openai.OpenAiErrorResponse;
import com.springairag.api.openai.OpenAiModelResponse;
import com.springairag.api.openai.OpenAiRagExtension;
import com.springairag.api.openai.OpenAiRagSource;
import com.springairag.core.chat.ChatCommand;
import com.springairag.core.chat.ChatEvent;
import com.springairag.core.chat.ChatExecutionResult;
import com.springairag.core.chat.ChatExecutionService;
import com.springairag.core.chat.ChatRequestFingerprint;
import com.springairag.core.chat.ChatTurnOperation;
import com.springairag.core.chat.ChatTurnOperationService;
import com.springairag.core.chat.ChatPrincipal;
import com.springairag.core.chat.IdempotencyKeyValidator;
import com.springairag.api.dto.ChatResponse;
import com.springairag.api.dto.EvidenceAssessment;
import com.springairag.core.diagnostics.RetrievalDiagnosticsService;
import com.springairag.core.diagnostics.RetrievalTraceSession;
import com.springairag.core.retrieval.RetrievalTraceHeaders;
import com.springairag.core.openai.OpenAiChatRequestMapper;
import com.springairag.core.openai.OpenAiModelAliasRegistry;
import com.springairag.core.openai.OpenAiRequestRetrievalScopeAdapter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Exceptions;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * OpenAI Chat Completions 的受控兼容入口。
 */
@RestController
@com.springairag.core.security.ApiRoutePolicy
@RequestMapping("/v1")
@ConditionalOnProperty(
        prefix = "rag.openai-compatibility",
        name = "enabled",
        havingValue = "true")
public class OpenAiCompatibilityController {

    private final OpenAiModelAliasRegistry aliasRegistry;
    private final OpenAiChatRequestMapper requestMapper;
    private final ChatExecutionService executionService;
    private final ObjectMapper objectMapper;
    private ChatTurnOperationService turnOperationService;  // optional-claim: ChatTurnOperationService 是无条件 @Service，null 分支只在测试里可达；守卫保留是因为幂等 claim 依赖它，缺失时不该凭空造出一个 claim
    private RetrievalDiagnosticsService diagnosticsService;  // optional-claim: RetrievalDiagnosticsService 是无条件 @Service，null 分支只在测试里可达；这个守卫真正的职责是 isEnabled() 功能开关，而不是"服务可能不存在"（Batch 822 已论证）

    public OpenAiCompatibilityController(
            OpenAiModelAliasRegistry aliasRegistry,
            OpenAiChatRequestMapper requestMapper,
            ChatExecutionService executionService,
            ObjectMapper objectMapper) {
        this.aliasRegistry = aliasRegistry;
        this.requestMapper = requestMapper;
        this.executionService = executionService;
        this.objectMapper = objectMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDiagnosticsService(RetrievalDiagnosticsService diagnosticsService) {
        this.diagnosticsService = diagnosticsService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTurnOperationService(ChatTurnOperationService service) {
        this.turnOperationService = service;
    }

    @GetMapping("/models")
    public OpenAiModelResponse.ListEnvelope listModels() {
        List<OpenAiModelResponse.Model> models = aliasRegistry.list().stream()
                .map(alias -> toModel(alias.alias()))
                .toList();
        return new OpenAiModelResponse.ListEnvelope("list", models);
    }

    @GetMapping("/models/{id}")
    public OpenAiModelResponse.Model getModel(@PathVariable String id) {
        return toModel(aliasRegistry.require(id).alias());
    }

    @com.springairag.core.security.ApiRoutePolicy(access = com.springairag.core.security.ApiRoutePolicy.Access.READ)
    @PostMapping(
            value = "/chat/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ResponseBodyEmitter> chatCompletions(
            @RequestBody OpenAiChatCompletionRequest request,
        HttpServletRequest httpRequest) {
        boolean streamRequested = Boolean.TRUE.equals(request.getStream());
        OpenAiChatRequestMapper.Declaration declaration = requestMapper
                .validateDeclaration(
                        request,
                        httpRequest == null
                                ? List.of()
                                : Collections.list(httpRequest.getHeaders(
                                        OpenAiRequestRetrievalScopeAdapter
                                                .COLLECTION_KEY_HEADER)));
        List<String> ignoredParameters = declaration == null
                ? List.of() : declaration.ignoredParameters();
        boolean includeUsage = declaration != null && declaration.includeUsage();
        ChatTurnOperationService.Prepared prepared =
                prepareTurn(request, httpRequest, includeUsage);
        ChatTurnOperationService.Claim claim =
                turnOperationService != null
                        ? turnOperationService.inspectExisting(prepared)
                        : null;
        if (claim != null && claim.replay()) {
            ChatResponse replay = turnOperationService.replay(claim);
            String completionId = keyedCompletionId(claim.operation().turnId());
            long created = claim.operation().createdAt().getEpochSecond();
            if (streamRequested) {
                return keyedReplayStream(
                        completionId,
                        created,
                        modelFor(claim.operation(), replay, request.getModel()),
                        replay,
                        claim,
                        ignoredParameters,
                        includeUsage);
            }
            return responseBuilder(
                    jsonResponse(toResponse(
                            completionId,
                            created,
                            modelFor(claim.operation(), replay, request.getModel()),
                            replay)),
                    claim,
                    null,
                    true,
                    ignoredParameters);
        }

        OpenAiChatRequestMapper.MappedRequest mapped;
        if (prepared != null && prepared.keyed()) {
            mapped = prepared.operation() != null
                    && prepared.operation().executionSnapshot() != null
                    ? requestMapper.mapFromExecutionSnapshot(
                            request,
                            httpRequest,
                            prepared.operation().sessionId(),
                            prepared.operation().executionSnapshot())
                    : requestMapper.map(request, httpRequest);
            claim = turnOperationService.claim(
                    prepared,
                    mapped.command(),
                    streamRequested
                            ? ChatTurnOperation.Transport.OPENAI_SSE
                            : ChatTurnOperation.Transport.OPENAI_JSON,
                    streamRequested);
            if (claim.replay()) {
                ChatResponse replay = turnOperationService.replay(claim);
                String completionId = keyedCompletionId(claim.operation().turnId());
                long created = claim.operation().createdAt().getEpochSecond();
                if (streamRequested) {
                    return keyedReplayStream(
                            completionId, created,
                            modelFor(claim.operation(), replay, request.getModel()),
                            replay, claim, ignoredParameters, includeUsage);
                }
                return responseBuilder(
                        jsonResponse(toResponse(
                                completionId, created,
                                modelFor(claim.operation(), replay, request.getModel()),
                                replay)),
                        claim, null, true, ignoredParameters);
            }
            mapped = new OpenAiChatRequestMapper.MappedRequest(
                    mapped.modelAlias(),
                    mapped.stream(),
                    turnOperationService.commandForClaim(
                            mapped.command(), claim));
        } else {
            mapped = requestMapper.map(request, httpRequest);
        }
        ChatCommand command = claim != null && claim.keyed()
                ? attachTrace(mapped.command())
                : attachTrace(mapped.command());
        String completionId = claim != null && claim.keyed()
                ? keyedCompletionId(claim.operation().turnId())
                : "chatcmpl-" + UUID.randomUUID().toString().replace("-", "");
        long created = claim != null && claim.keyed()
                ? claim.operation().createdAt().getEpochSecond()
                : Instant.now().getEpochSecond();
        String traceId = command.retrievalTraceSession() != null
                ? command.retrievalTraceSession().traceId().toString()
                : null;
        if (!mapped.stream()) {
            try {
                if (claim != null && claim.keyed()) {
                    ChatExecutionService.PreparedExecution preparedExecution =
                            executionService.prepareForOperation(
                                    command,
                                    claim.sessionLease(),
                                    false);
                    ChatResponse nativeResponse =
                            turnOperationService.completePrepared(
                                    claim, preparedExecution);
                    executionService.finalizePreparedOperation(
                            preparedExecution);
                    return responseBuilder(
                            jsonResponse(toResponse(
                                    completionId,
                                    created,
                                    mapped.modelAlias(),
                                    nativeResponse)),
                            claim,
                            traceId,
                            false,
                            ignoredParameters);
                }
                ChatExecutionResult result = executionService.execute(command);
                ChatResponse nativeResponse = toNativeResponse(result);
                return responseBuilder(
                        jsonResponse(toResponse(
                                completionId, created, mapped.modelAlias(),
                                nativeResponse)),
                        claim,
                        traceId,
                        false,
                        ignoredParameters);
            } catch (RuntimeException error) {
                if (claim != null && claim.keyed()) {
                    turnOperationService.fail(claim, error);
                }
                throw error;
            } finally {
                if (claim != null && claim.keyed()
                        && claim.sessionLease() != null) {
                    // The durable commit consumes the lease; release is a
                    // token-fenced no-op after a successful transaction.
                    // It also prevents a failed provider attempt from
                    // leaving an orphan session lease.
            releaseSessionLease(claim);
                }
            }
        }

        if (claim != null && claim.keyed()) {
            try {
                ChatExecutionService.PreparedExecution preparedExecution =
                        executionService.prepareForOperation(
                                command,
                                claim.sessionLease(),
                                true);
                ChatResponse nativeResponse =
                        turnOperationService.completePrepared(
                                claim, preparedExecution);
                executionService.finalizePreparedOperation(
                        preparedExecution);
                return keyedSnapshotStream(
                        completionId,
                        created,
                        mapped.modelAlias(),
                        nativeResponse,
                        claim,
                        false,
                        ignoredParameters,
                        includeUsage);
            } catch (RuntimeException error) {
                turnOperationService.fail(claim, error);
                throw error;
            } finally {
                releaseSessionLease(claim);
            }
        }
        SseEmitter streamEmitter = streamResponse(
                completionId, created,
                new OpenAiChatRequestMapper.MappedRequest(
                        mapped.modelAlias(), mapped.stream(), command),
                claim,
                includeUsage);
        return responseBuilder(
                streamEmitter, claim, traceId, false, ignoredParameters);
    }

    private void releaseSessionLease(
            ChatTurnOperationService.Claim claim) {
        if (turnOperationService != null) {
            turnOperationService.release(claim);
        }
    }

    private ChatCommand attachTrace(ChatCommand command) {
        if (diagnosticsService == null || !diagnosticsService.isEnabled()) {
            return command;
        }
        RetrievalTraceSession session = diagnosticsService.createSession(
                command.principal(),
                RetrievalTraceHeaders.OPERATION_OPENAI_CHAT,
                command.sessionId());
        return command.withTraceSession(session);
    }

    private ResponseBodyEmitter jsonResponse(Object value) {
        ResponseBodyEmitter emitter = new ResponseBodyEmitter(0L);
        try {
            emitter.send(value, MediaType.APPLICATION_JSON);
            emitter.complete();
        } catch (java.io.IOException error) {
            emitter.completeWithError(error);
        }
        return emitter;
    }

    private SseEmitter streamResponse(
            String id,
            long created,
            OpenAiChatRequestMapper.MappedRequest mapped,
            ChatTurnOperationService.Claim claim,
            boolean includeUsage) {
        String role = toJson(
                new OpenAiChatCompletionChunk(
                        id,
                        "chat.completion.chunk",
                        created,
                        mapped.modelAlias(),
                        List.of(new OpenAiChatCompletionChunk.Choice(
                                0,
                                new OpenAiChatCompletionChunk.Delta(
                                        "assistant", null),
                                null))));
        AtomicReference<OpenAiRagExtension> evidence = new AtomicReference<>();
        AtomicReference<OpenAiChatCompletionResponse.Usage> streamUsage =
                new AtomicReference<>();
        Flux<String> events =
                executionService.stream(mapped.command())
                        .doOnNext(event -> {
                            if (event instanceof ChatEvent.SourcesAvailable sources) {
                                evidence.set(new OpenAiRagExtension(
                                null,
                                null,
                                safeSources(sources.sources()),
                                        sources.citationRegistry(),
                                        Map.of()));
                            }
                            if (event instanceof ChatEvent.Completed completed) {
                                streamUsage.set(usageOrZero(completed.usage()));
                            }
                        })
                        .concatMap(event -> mapEvent(
                                id, created, mapped.modelAlias(), event, evidence));
        Flux<String> tail = includeUsage
                ? Flux.defer(() -> Flux.just(
                        usageChunk(id, created, mapped.modelAlias(),
                                streamUsage.get()), "[DONE]"))
                : Flux.just("[DONE]");
        Flux<String> response = Flux.concat(
                        Flux.just(role),
                        events,
                        tail)
                .onErrorResume(error -> includeUsage
                        ? Flux.just(
                                toJson(toStreamError(error)),
                                usageChunk(id, created, mapped.modelAlias(), ZERO_USAGE),
                                "[DONE]")
                        : Flux.just(
                                toJson(toStreamError(error)),
                                "[DONE]"));

        SseEmitter emitter = new SseEmitter(0L);
        AtomicReference<Disposable> subscription = new AtomicReference<>();
        AtomicBoolean terminated = new AtomicBoolean();
        Runnable dispose = () -> {
            terminated.set(true);
            Disposable active = subscription.get();
            if (active != null) {
                active.dispose();
            }
        };
        emitter.onCompletion(dispose);
        emitter.onTimeout(dispose);
        emitter.onError(error -> dispose.run());

        Disposable active = response.subscribe(
                value -> send(emitter, value),
                emitter::completeWithError,
                emitter::complete);
        subscription.set(active);
        if (terminated.get()) {
            active.dispose();
        }
        return emitter;
    }

    private ResponseEntity<ResponseBodyEmitter> keyedReplayStream(
            String id,
            long created,
            String model,
            ChatResponse response,
            ChatTurnOperationService.Claim claim,
            List<String> ignoredParameters,
            boolean includeUsage) {
        return keyedSnapshotStream(
                id, created, model, response, claim, true,
                ignoredParameters, includeUsage);
    }

    private ResponseEntity<ResponseBodyEmitter> keyedSnapshotStream(
            String id,
            long created,
            String model,
            ChatResponse response,
            ChatTurnOperationService.Claim claim,
            boolean replay,
            List<String> ignoredParameters,
            boolean includeUsage) {
        String role = toJson(new OpenAiChatCompletionChunk(
                id, "chat.completion.chunk", created, model,
                List.of(new OpenAiChatCompletionChunk.Choice(
                        0,
                        new OpenAiChatCompletionChunk.Delta("assistant", null),
                        null))));
        String content = toJson(new OpenAiChatCompletionChunk(
                id, "chat.completion.chunk", created, model,
                List.of(new OpenAiChatCompletionChunk.Choice(
                        0,
                        new OpenAiChatCompletionChunk.Delta(null,
                                response.getAnswer()),
                        null))));
        String finish = toJson(new OpenAiChatCompletionChunk(
                id, "chat.completion.chunk", created, model,
                List.of(new OpenAiChatCompletionChunk.Choice(
                        0,
                        new OpenAiChatCompletionChunk.Delta(null, null),
                        normalizeFinishReason(response.getFinishReason()))),
                rag(response)));
        SseEmitter emitter = new SseEmitter(0L);
        try {
            emitter.send(SseEmitter.event().data(utf8Frame(role)));
            emitter.send(SseEmitter.event().data(utf8Frame(content)));
            emitter.send(SseEmitter.event().data(utf8Frame(finish)));
            if (includeUsage) {
                emitter.send(SseEmitter.event().data(utf8Frame(
                        usageChunk(id, created, model,
                                usageOrZero(response.getUsage())))));
            }
            emitter.send(SseEmitter.event().data(utf8Frame("[DONE]")));
            emitter.complete();
        } catch (java.io.IOException error) {
            emitter.completeWithError(error);
        }
        return responseBuilder(
                emitter, claim, null, replay, ignoredParameters);
    }

    private ResponseEntity.BodyBuilder responseHeaders(
            ChatTurnOperationService.Claim claim,
            String traceId,
            boolean replay,
            List<String> ignoredParameters) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        if (claim != null && claim.keyed()) {
            builder.header("X-RAG-Turn-Id",
                    claim.operation().turnId().toString());
            builder.header("X-RAG-Idempotent-Replay",
                    Boolean.toString(replay));
        }
        if (traceId != null) {
            builder.header(RetrievalTraceHeaders.TRACE_ID, traceId);
        }
        if (ignoredParameters != null && !ignoredParameters.isEmpty()) {
            builder.header("X-RAG-Ignored-Parameters",
                    String.join(",", ignoredParameters));
        }
        return builder;
    }

    private ResponseEntity<ResponseBodyEmitter> responseBuilder(
            ResponseBodyEmitter body,
            ChatTurnOperationService.Claim claim,
            String traceId,
            boolean replay,
            List<String> ignoredParameters) {
        return responseHeaders(claim, traceId, replay, ignoredParameters)
                .contentType(body instanceof SseEmitter
                        ? MediaType.TEXT_EVENT_STREAM
                        : MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noCache())
                .body(body);
    }

    private ChatTurnOperationService.Prepared prepareTurn(
            OpenAiChatCompletionRequest request,
            HttpServletRequest httpRequest) {
        return prepareTurn(request, httpRequest, false);
    }

    private ChatTurnOperationService.Prepared prepareTurn(
            OpenAiChatCompletionRequest request,
            HttpServletRequest httpRequest,
            boolean includeUsage) {
        if (turnOperationService == null) {
            return null;
        }
        List<String> idempotencyKeys = httpRequest == null
                ? List.of()
                : Collections.list(httpRequest.getHeaders("Idempotency-Key"));
        if (IdempotencyKeyValidator.normalize(idempotencyKeys) == null) {
            return turnOperationService.prepare(
                    ChatPrincipal.from(httpRequest),
                    idempotencyKeys,
                    null);
        }
        return turnOperationService.prepare(
                ChatPrincipal.from(httpRequest),
                idempotencyKeys,
                ChatRequestFingerprint.openAiRequest(
                        request,
                        objectMapper,
                        httpRequest == null
                                ? List.of()
                                : Collections.list(httpRequest.getHeaders(
                                        OpenAiRequestRetrievalScopeAdapter
                                                .COLLECTION_KEY_HEADER)),
                        includeUsage));
    }

    private ChatResponse toNativeResponse(ChatExecutionResult result) {
        return ChatResponse.builder()
                .answer(result.answer())
                .sessionId(result.sessionId())
                .traceId(result.traceId())
                .mode(result.mode())
                .requestedModel(result.requestedModel())
                .resolvedModel(result.resolvedModel())
                .sources(result.sources())
                .usage(result.usage())
                .finishReason(result.finishReason())
                .evidenceAssessment(result.evidenceAssessment())
                .metadata(result.metadata())
                .stepMetrics(result.stepMetrics())
                .build();
    }

    private String modelFor(ChatResponse response, String fallback) {
        return response.getRequestedModel() != null
                ? response.getRequestedModel()
                : fallback;
    }

    private String modelFor(
            ChatTurnOperation operation,
            ChatResponse response,
            String fallback) {
        if (operation != null && operation.executionSnapshot() != null) {
            try {
                JsonNode snapshot = objectMapper.readTree(
                        operation.executionSnapshot());
                String publicAlias = snapshot.path("publicModelAlias")
                        .asText(null);
                if (publicAlias != null && !publicAlias.isBlank()
                        && !"DEFAULT".equals(publicAlias)) {
                    return publicAlias;
                }
                String declared = snapshot.path("declaredModelIdentifier")
                        .asText(null);
                if (declared != null && !declared.isBlank()
                        && !"DEFAULT".equals(declared)) {
                    return declared;
                }
                if ("DEFAULT".equals(declared)) {
                    return fallback;
                }
            } catch (JsonProcessingException ignored) {
                // Fall back to the immutable business response field below.
            }
        }
        return modelFor(response, fallback);
    }

    private String keyedCompletionId(UUID turnId) {
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(("openai-completion-v1:" + turnId)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "chatcmpl-rag-" + java.util.HexFormat.of().formatHex(bytes);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private Flux<String> mapEvent(
            String id,
            long created,
            String model,
            ChatEvent event) {
        return mapEvent(id, created, model, event, new AtomicReference<>());
    }

    private Flux<String> mapEvent(
            String id,
            long created,
            String model,
            ChatEvent event,
            AtomicReference<OpenAiRagExtension> evidence) {
        if (event instanceof ChatEvent.ContentDelta delta) {
            return Flux.just(toJson(
                    new OpenAiChatCompletionChunk(
                            id,
                            "chat.completion.chunk",
                            created,
                            model,
                            List.of(new OpenAiChatCompletionChunk.Choice(
                                    0,
                                    new OpenAiChatCompletionChunk.Delta(
                                            null, delta.content()),
                                    null)))));
        }
        if (event instanceof ChatEvent.Completed completed) {
            OpenAiRagExtension prior = evidence.get();
            OpenAiRagExtension extension = ragOrNull(
                    completed.traceId(),
                    evidenceAssessment(completed.metadata()),
                    prior == null ? List.of() : prior.sources(),
                    citationRegistry(completed.metadata(), prior),
                    collectionCoverage(completed.metadata(), prior),
                    modelSafetyRefusal(completed.metadata()), completed.finishReason(), answerContract(completed.metadata()));
            return Flux.just(toJson(
                    new OpenAiChatCompletionChunk(
                            id,
                            "chat.completion.chunk",
                            created,
                            model,
                            List.of(new OpenAiChatCompletionChunk.Choice(
                                    0,
                                    new OpenAiChatCompletionChunk.Delta(
                                            null, null),
                                    normalizeFinishReason(
                                            completed.finishReason()))),
                            extension)));
        }
        return Flux.empty();
    }

    private OpenAiChatCompletionResponse toResponse(
            String id,
            long created,
            String model,
            ChatExecutionResult result) {
        return new OpenAiChatCompletionResponse(
                id,
                "chat.completion",
                created,
                model,
                List.of(new OpenAiChatCompletionResponse.Choice(
                        0,
                        new OpenAiChatCompletionResponse.AssistantMessage(
                                "assistant", result.answer()),
                        normalizeFinishReason(result.finishReason()))),
                usage(result.usage()),
                rag(result));
    }

    private OpenAiChatCompletionResponse toResponse(
            String id,
            long created,
            String model,
            ChatResponse response) {
        return new OpenAiChatCompletionResponse(
                id,
                "chat.completion",
                created,
                model,
                List.of(new OpenAiChatCompletionResponse.Choice(
                        0,
                        new OpenAiChatCompletionResponse.AssistantMessage(
                                "assistant", response.getAnswer()),
                        normalizeFinishReason(response.getFinishReason()))),
                usage(response.getUsage()),
                rag(response));
    }

    private OpenAiRagExtension rag(ChatExecutionResult result) {
        return ragOrNull(
                result.traceId(),
                result.evidenceAssessment(),
                safeSources(result.sources()),
                citationRegistry(result.metadata(), null),
                collectionCoverage(result.metadata(), null),
                modelSafetyRefusal(result.metadata()), result.finishReason(), answerContract(result.metadata()));
    }

    private OpenAiRagExtension rag(ChatResponse response) {
        return ragOrNull(
                response.getTraceId(),
                response.getEvidenceAssessment(),
                safeSources(response.getSources()),
                citationRegistry(response.getMetadata(), null),
                collectionCoverage(response.getMetadata(), null),
                modelSafetyRefusal(response.getMetadata()), response.getFinishReason(), answerContract(response.getMetadata()));
    }

    private OpenAiRagExtension ragOrNull(
            String traceId,
            EvidenceAssessment assessment,
            List<OpenAiRagSource> sources,
            Map<String, Object> citationRegistry,
            Map<String, Object> collectionCoverage,
            Boolean modelSafetyRefusal, String finishReason, Map<String, Object> contract) {
        if ((traceId == null || traceId.isBlank())
                && assessment == null
                && (sources == null || sources.isEmpty())
                && (citationRegistry == null || citationRegistry.isEmpty())
                && (collectionCoverage == null || collectionCoverage.isEmpty())
                && !Boolean.TRUE.equals(modelSafetyRefusal) && contract.isEmpty()) {
            return null;
        }
        var outcome = "FAILED".equals(contract.get("status")) && !Boolean.TRUE.equals(modelSafetyRefusal)
                && (assessment == null || !assessment.safeAnswerApplied())
                ? new com.springairag.api.dto.AnswerOutcome("SAFE_FALLBACK", "answer_contract_failed")
                : com.springairag.api.dto.AnswerOutcome.from(Boolean.TRUE.equals(modelSafetyRefusal), assessment, finishReason);
        return new OpenAiRagExtension(
                traceId, assessment, sources, citationRegistry, collectionCoverage, modelSafetyRefusal,
                outcome, contract);
    }

    private Map<String, Object> answerContract(Map<String, Object> metadata) {
        if (metadata != null && metadata.get("answerContract") instanceof Map<?, ?> contract) {
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            contract.forEach((key, value) -> result.put(String.valueOf(key), value));
            return Map.copyOf(result);
        }
        return Map.of();
    }

    private Boolean modelSafetyRefusal(Map<String, Object> metadata) {
        return metadata != null && Boolean.TRUE.equals(metadata.get("modelSafetyRefusal")) ? Boolean.TRUE : null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> collectionCoverage(
            Map<String, Object> metadata,
            OpenAiRagExtension prior) {
        Object direct = metadata == null ? null : metadata.get("collectionCoverage");
        if (direct instanceof Map<?, ?> map) {
            Map<String, Object> copy = new java.util.LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null) {
                    copy.put(String.valueOf(key), value);
                }
            });
            return Map.copyOf(copy);
        }
        Object retrieval = metadata == null ? null : metadata.get("retrieval");
        if (retrieval instanceof Map<?, ?> retrievalMap) {
            Object scope = retrievalMap.get("scope");
            if (scope instanceof Map<?, ?> scopeMap) {
                Object coverage = scopeMap.get("collectionCoverage");
                if (coverage instanceof Map<?, ?> coverageMap) {
                    Map<String, Object> copy = new java.util.LinkedHashMap<>();
                    coverageMap.forEach((key, value) -> {
                        if (key != null) {
                            copy.put(String.valueOf(key), value);
                        }
                    });
                    return Map.copyOf(copy);
                }
            }
        }
        return prior == null ? Map.of() : prior.collectionCoverage();
    }

    private List<OpenAiRagSource> safeSources(
            List<? extends com.springairag.api.dto.ChatSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return List.of();
        }
        return sources.stream()
                .map(OpenAiRagSource::from)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    private EvidenceAssessment evidenceAssessment(Map<String, Object> metadata) {
        Object value = metadata == null ? null : metadata.get("evidenceAssessment");
        if (value instanceof Map<?, ?>) {
            try {
                return objectMapper.convertValue(value, EvidenceAssessment.class);
            } catch (IllegalArgumentException ignored) { return null; }
        }
        return value instanceof EvidenceAssessment assessment ? assessment : null;
    }

    private Map<String, Object> citationRegistry(
            Map<String, Object> metadata,
            OpenAiRagExtension prior) {
        Object value = metadata == null ? null : metadata.get("citationRegistry");
        if (value instanceof Map<?, ?> registry) {
            Map<String, Object> copy = new java.util.LinkedHashMap<>();
            registry.forEach((key, entry) -> {
                if (key != null) {
                    copy.put(String.valueOf(key), entry);
                }
            });
            return Map.copyOf(copy);
        }
        return prior == null ? Map.of() : prior.citationRegistry();
    }

    private static final OpenAiChatCompletionResponse.Usage ZERO_USAGE =
            new OpenAiChatCompletionResponse.Usage(0, 0, 0);

    private OpenAiChatCompletionResponse.Usage usage(
            Map<String, Object> usage) {
        if (usage == null || usage.isEmpty()) {
            return null;
        }
        return new OpenAiChatCompletionResponse.Usage(
                integer(usage.get("promptTokens")),
                integer(usage.get("completionTokens")),
                integer(usage.get("totalTokens")));
    }

    private OpenAiChatCompletionResponse.Usage usageOrZero(
            Map<String, Object> usage) {
        OpenAiChatCompletionResponse.Usage resolved = usage(usage);
        return resolved == null ? ZERO_USAGE : resolved;
    }

    private String usageChunk(
            String id, long created, String model,
            OpenAiChatCompletionResponse.Usage usage) {
        return toJson(new OpenAiChatCompletionChunk(
                id,
                "chat.completion.chunk",
                created,
                model,
                List.of(),
                null,
                usage));
    }

    private Integer integer(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    private String normalizeFinishReason(String value) {
        return value == null || value.isBlank()
                ? "stop"
                : value.toLowerCase(Locale.ROOT);
    }

    private OpenAiModelResponse.Model toModel(String alias) {
        return new OpenAiModelResponse.Model(
                alias, "model", 0L, "spring-ai-rag");
    }

    private OpenAiErrorResponse toStreamError(Throwable error) {
        if (error instanceof com.springairag.core.openai.OpenAiProtocolException e) {
            return OpenAiErrorResponse.of(
                    e.getMessage(), e.getType(), e.getParam(), e.getCode());
        }
        if (error instanceof com.springairag.core.exception.RagException e) {
            return OpenAiErrorResponse.of(
                    e.getMessage(),
                    e.getErrorCodeEnum().getHttpStatus() >= 500
                            ? "server_error"
                            : "invalid_request_error",
                    null,
                    e.getErrorCodeEnum().getCode()).withFailureDetails(
                            com.springairag.core.resilience.UpstreamFailureClassifier.classify(error));
        }
        return OpenAiErrorResponse.of(
                "The RAG service could not complete the streaming request",
                "server_error",
                null,
                "service_unavailable").withFailureDetails(
                        com.springairag.core.resilience.UpstreamFailureClassifier.classify(error));
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(
                    "Failed to serialize OpenAI compatibility response", e);
        }
    }

    /**
     * 把一帧载荷包成 SSE data 的 UTF-8 字节。
     *
     * <p><b>不能直接送 String</b>：Spring 把 {@code SseEmitter.event()
     * .data(String)} 的载荷交给 {@code StringHttpMessageConverter}，而它的
     * 默认字符集是 ISO-8859-1（{@code text/event-stream} 不带 charset）。
     * 实测后果是 /v1/chat/completions 的流式响应里<b>所有非 ASCII 字符都被
     * 写成 {@code ?}</b>——中文答案、模型别名、上游错误消息一律如此；响应体
     * 里连一个 &gt;0x7F 的字节都没有，客户端拿到的是 {@code ????}。
     *
     * <p>为什么 {@code RagChatController} 的 SSE 不中招：它送的是 Map 对象
     * 而不是预序列化的字符串，走 Jackson 转换器，UTF-8 正常。只有这个兼容
     * 入口送的是字符串。
     *
     * <p>给 {@code data()} 补 {@code MediaType.APPLICATION_JSON} 没用：
     * {@code StringHttpMessageConverter} 排在 Jackson 前面且接受任意媒体
     * 类型，仍然按 ISO-8859-1 写出（实测同样全部变 {@code ?}）。传
     * {@code byte[]} 才会落到 {@code ByteArrayHttpMessageConverter} 原样
     * 写出。
     *
     * <p>{@code data(byte[])} 不走 SseEmitter 对 String 做的换行拆分
     * （把换行改写成 {@code data:} 前缀）。本类送出的载荷是 Jackson 紧凑
     * 输出与 {@code [DONE]}，均为单行，没有行为差异。
     */
    private static Object utf8Frame(String value) {
        return value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private void send(SseEmitter emitter, String value) {
        try {
            emitter.send(SseEmitter.event().data(utf8Frame(value)));
        } catch (java.io.IOException error) {
            throw Exceptions.propagate(error);
        }
    }
}
