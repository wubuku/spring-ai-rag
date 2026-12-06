package com.springairag.core.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.openai.OpenAiChatCompletionChunk;
import com.springairag.api.openai.OpenAiChatCompletionRequest;
import com.springairag.api.openai.OpenAiChatCompletionResponse;
import com.springairag.core.chat.ChatRequestFingerprint;
import com.springairag.core.config.RagOpenAiCompatibilityProperties;
import com.springairag.core.config.RagProperties;
import com.springairag.core.retrieval.RetrievalScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * LENIENT 参数兼容的确定性映射契约；STRICT 行为保持不变由既有测试矩阵守护。
 */
class OpenAiLenientModeMapperTest {

    private ObjectMapper objectMapper;
    private OpenAiRequestRetrievalScopeAdapter scopeAdapter;
    private RagProperties properties;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        scopeAdapter = mock(OpenAiRequestRetrievalScopeAdapter.class);
        when(scopeAdapter.resolve(any(), any()))
                .thenReturn(RetrievalScope.unscoped());
        properties = new RagProperties();
        properties.getOpenAiCompatibility().setParameterMode(
                RagOpenAiCompatibilityProperties.ParameterMode.LENIENT);
        properties.getOpenAiCompatibility().getModels().put(
                "rag-default",
                new RagOpenAiCompatibilityProperties.ModelAlias());
    }

    private OpenAiChatRequestMapper mapper() {
        return new OpenAiChatRequestMapper(
                new OpenAiModelAliasRegistry(properties), scopeAdapter, properties);
    }

    private OpenAiChatCompletionRequest parse(String json) throws Exception {
        return objectMapper.readValue(json, OpenAiChatCompletionRequest.class);
    }

    private OpenAiChatRequestMapper.Declaration validate(String json)
            throws Exception {
        return mapper().validateDeclaration(parse(json));
    }

    @Test
    void strictStillRejectsSamplingAndStreamOptions() throws Exception {
        properties.getOpenAiCompatibility().setParameterMode(
                RagOpenAiCompatibilityProperties.ParameterMode.STRICT);
        OpenAiChatCompletionRequest request = parse("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "temperature":0.5}
                """);
        OpenAiProtocolException error = assertThrows(
                OpenAiProtocolException.class,
                () -> mapper().validateDeclaration(request));
        assertEquals("temperature", error.getParam());
        assertEquals("unsupported_parameter", error.getCode());

        OpenAiChatCompletionRequest streamOptions = parse("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "stream":true,"stream_options":{"include_usage":true}}
                """);
        error = assertThrows(OpenAiProtocolException.class,
                () -> mapper().validateDeclaration(streamOptions));
        assertEquals("stream_options", error.getParam());
        assertEquals("unsupported_parameter", error.getCode());
    }

    @Test
    void lenientAcceptsAndReportsHarmlessFieldsInSortedOrder() throws Exception {
        var declaration = validate("""
                {"model":"rag-default","messages":[
                   {"role":"user","content":"hi","name":"alice"}],
                 "temperature":0.7,"top_p":0.9,"max_tokens":100,
                 "presence_penalty":0.1,"seed":42,"user":"u-1"}
                """);
        assertEquals(List.of(
                        "max_tokens",
                        "messages[].name",
                        "presence_penalty",
                        "seed",
                        "temperature",
                        "top_p",
                        "user"),
                declaration.ignoredParameters());
    }

    @Test
    void lenientValidatesSamplingRangesBeforeIgnoring() throws Exception {
        assertInvalidValue("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "temperature":2.1}
                """, "temperature");
        assertInvalidValue("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "top_p":0}
                """, "top_p");
        assertInvalidValue("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "max_tokens":0}
                """, "max_tokens");
        assertInvalidValue("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "max_completion_tokens":-1}
                """, "max_completion_tokens");
    }

    private void assertInvalidValue(String json, String field) throws Exception {
        OpenAiChatCompletionRequest request = parse(json);
        OpenAiProtocolException error = assertThrows(
                OpenAiProtocolException.class,
                () -> mapper().validateDeclaration(request));
        assertEquals(field, error.getParam());
        assertEquals("invalid_value", error.getCode());
    }

    @Test
    void streamOptionsUsageIsValidatedAndOnlyPromisedForStreaming()
            throws Exception {
        assertTrue(validate("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "stream":true,"stream_options":{"include_usage":true}}
                """).includeUsage());
        assertFalse(validate("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "stream":false,"stream_options":{"include_usage":true}}
                """).includeUsage());
        assertInvalidValue("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "stream":true,"stream_options":{"include_usage":"yes"}}
                """, "stream_options");
        assertInvalidValue("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "stream":true,"stream_options":{"include_usage":true,"extra":1}}
                """, "stream_options");
    }

    @Test
    void lenientStillFailsClosedOnCapabilitiesAndUnknownFields()
            throws Exception {
        List<String> rejected = List.of(
                """
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "tools":[]}
                """,
                """
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "tool_choice":"auto"}
                """,
                """
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "functions":[]}
                """,
                """
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "response_format":{"type":"json_object"}}
                """,
                """
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "n":2}
                """,
                """
                {"model":"rag-default","messages":[{"role":"tool","content":"hi"}]}
                """,
                """
                {"model":"rag-default","messages":[{"role":"user","content":[
                   {"type":"image_url","image_url":{"url":"x"}}]}]}
                """,
                """
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "rag":{"typo":true}}
                """,
                """
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "temprature":0.5}
                """);
        for (String json : rejected) {
            OpenAiChatCompletionRequest request = parse(json);
            assertThrows(OpenAiProtocolException.class,
                    () -> mapper().validateDeclaration(request), json);
        }
    }

    @Test
    void ignoredParametersDoNotAffectFingerprintButUsageDoes() throws Exception {
        OpenAiChatCompletionRequest plain = parse("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}]}
                """);
        OpenAiChatCompletionRequest withIgnored = parse("""
                {"model":"rag-default","messages":[{"role":"user","content":"hi"}],
                 "temperature":0.5,"seed":7}
                """);
        assertEquals(
                ChatRequestFingerprint.openAiRequest(plain, objectMapper).sha256(),
                ChatRequestFingerprint.openAiRequest(withIgnored, objectMapper).sha256());

        String withoutUsage = ChatRequestFingerprint.openAiRequest(
                plain, objectMapper, List.of(), false).sha256();
        String withUsage = ChatRequestFingerprint.openAiRequest(
                plain, objectMapper, List.of(), true).sha256();
        assertNotEquals(withoutUsage, withUsage);
        assertEquals(withoutUsage,
                ChatRequestFingerprint.openAiRequest(plain, objectMapper).sha256(),
                "STRICT fingerprint must stay byte-identical");
    }

    @Test
    void chunkUsageKeepsExistingConstructorsAndSerializesUsage() throws Exception {
        String fiveArg = objectMapper.writeValueAsString(
                new OpenAiChatCompletionChunk("id", "chat.completion.chunk", 1L,
                        "rag-default", List.of()));
        assertFalse(fiveArg.contains("\"usage\""));

        String sevenArg = objectMapper.writeValueAsString(
                new OpenAiChatCompletionChunk("id", "chat.completion.chunk", 1L,
                        "rag-default", List.of(), null,
                        new OpenAiChatCompletionResponse.Usage(3, 7, 10)));
        assertTrue(sevenArg.contains("\"choices\":[]"));
        assertTrue(sevenArg.contains("\"prompt_tokens\":3"));
        assertTrue(sevenArg.contains("\"completion_tokens\":7"));
        assertTrue(sevenArg.contains("\"total_tokens\":10"));
    }

    @Test
    void lenientWithIgnoreClientToolsAcceptsToolDeclarationsAndReportsThem() throws Exception {
        properties.getOpenAiCompatibility().setParameterMode(
                RagOpenAiCompatibilityProperties.ParameterMode.LENIENT);
        properties.getOpenAiCompatibility().setIgnoreClientTools(true);
        OpenAiChatCompletionRequest request = parse("""
                {"model":"rag-default",
                 "messages":[{"role":"user","content":"hi"}],
                 "tools":[{"type":"function","function":{"name":"bash"}}],
                 "tool_choice":"auto",
                 "parallel_tool_calls":true}
                """);
        OpenAiChatRequestMapper.Declaration declaration =
                mapper().validateDeclaration(request);
        assertEquals(List.of("parallel_tool_calls", "tool_choice", "tools"),
                declaration.ignoredParameters());

        // 即使开启 ignore-client-tools，response_format 与 role=tool 仍 fail-closed
        OpenAiChatCompletionRequest withResponseFormat = parse("""
                {"model":"rag-default",
                 "messages":[{"role":"user","content":"hi"}],
                 "response_format":{"type":"json_object"}}
                """);
        assertThrows(OpenAiProtocolException.class,
                () -> mapper().validateDeclaration(withResponseFormat));
    }
}
