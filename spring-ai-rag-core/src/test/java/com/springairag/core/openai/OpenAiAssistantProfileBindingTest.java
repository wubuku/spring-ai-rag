package com.springairag.core.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.enums.ChatMode;
import com.springairag.api.enums.CollectionScopeMode;
import com.springairag.api.openai.OpenAiChatCompletionRequest;
import com.springairag.core.service.AssistantProfileService;
import com.springairag.core.config.RagOpenAiCompatibilityProperties;
import com.springairag.core.config.RagProperties;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.service.CollectionRetrievalScopeResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@DisplayName("OpenAI Assistant Profile Binding & ACL Intersection Tests (WP3)")
class OpenAiAssistantProfileBindingTest {

    @Test
    @DisplayName("Exposes enabled AssistantProfile as OpenAI model and resolves default collections with zero headers")
    void resolvesDynamicProfileAndPassesProfileKey() {
        RagProperties props = new RagProperties();
        props.getOpenAiCompatibility().setEnabled(true);
        props.getOpenAiCompatibility().setExposeAssistantProfilesAsModels(true);
        props.getOpenAiCompatibility().setRequireExplicitScope(true);
        props.getOpenAiCompatibility().setParameterMode(RagOpenAiCompatibilityProperties.ParameterMode.LENIENT);
        props.getOpenAiCompatibility().setIgnoreClientTools(true);
        props.getAssistantProfiles().setEnabled(true);

        AssistantProfileService profileService = Mockito.mock(AssistantProfileService.class);
        AssistantProfileService.OpenAiProfileSummary summary =
                new AssistantProfileService.OpenAiProfileSummary(
                        "twin-ludi", "KNOWLEDGE", null, List.of("ludi-kb"), true);

        when(profileService.isEnabled()).thenReturn(true);
        when(profileService.listExposedOpenAiProfileSummaries()).thenReturn(List.of(summary));
        when(profileService.findEnabledOpenAiProfileSummary("twin-ludi")).thenReturn(Optional.of(summary));
        when(profileService.parseChatMode("KNOWLEDGE")).thenReturn(ChatMode.KNOWLEDGE);

        OpenAiModelAliasRegistry registry = new OpenAiModelAliasRegistry(props);
        registry.setAssistantProfileService(profileService);

        assertEquals(1, registry.list().size());
        assertEquals("twin-ludi", registry.list().getFirst().alias());

        CollectionRetrievalScopeResolver scopeResolver = Mockito.mock(CollectionRetrievalScopeResolver.class);
        RetrievalScope expectedScope = new RetrievalScope(
                RetrievalScope.CollectionFilter.SELECTED,
                List.of(42L), List.of(), null, false);
        when(scopeResolver.resolve(eq(CollectionScopeMode.SELECTED_COLLECTIONS), any(), eq(List.of("ludi-kb")),
                any(), any(), any())).thenReturn(expectedScope);

        OpenAiRequestRetrievalScopeAdapter scopeAdapter = new OpenAiRequestRetrievalScopeAdapter(scopeResolver, props);
        OpenAiChatRequestMapper mapper = new OpenAiChatRequestMapper(registry, scopeAdapter, props);

        OpenAiChatCompletionRequest req = new OpenAiChatCompletionRequest();
        req.setModel("twin-ludi");
        OpenAiChatCompletionRequest.Message msg = new OpenAiChatCompletionRequest.Message();
        msg.setRole("user");
        msg.setContent(new ObjectMapper().getNodeFactory().textNode("怎么看 AI 编程？"));
        req.setMessages(List.of(msg));

        HttpServletRequest httpReq = Mockito.mock(HttpServletRequest.class);
        OpenAiChatRequestMapper.MappedRequest mapped = mapper.map(req, httpReq);

        assertEquals("twin-ludi", mapped.modelAlias());
        assertEquals("twin-ludi", mapped.command().clientMetadata().get("assistantProfileKey"));
        assertEquals(List.of(42L), mapped.command().retrievalScope().collectionIds());
    }

    @Test
    @DisplayName("Fail-closed 403 when API key ACL does not allow Profile default collections")
    void rejectsWith403WhenAclIntersectionEmpty() {
        RagProperties props = new RagProperties();
        props.getOpenAiCompatibility().setEnabled(true);
        props.getOpenAiCompatibility().setRequireExplicitScope(true);

        CollectionRetrievalScopeResolver scopeResolver = Mockito.mock(CollectionRetrievalScopeResolver.class);
        when(scopeResolver.resolve(eq(CollectionScopeMode.SELECTED_COLLECTIONS), any(), eq(List.of("secret-kb")),
                any(), any(), any())).thenThrow(new SecurityException("denied"));

        OpenAiRequestRetrievalScopeAdapter adapter = new OpenAiRequestRetrievalScopeAdapter(scopeResolver, props);
        HttpServletRequest httpReq = Mockito.mock(HttpServletRequest.class);

        OpenAiProtocolException ex = assertThrows(OpenAiProtocolException.class,
                () -> adapter.resolve(null, httpReq, List.of("secret-kb")));
        assertEquals(403, ex.getStatus());
        assertEquals("collection_not_allowed", ex.getCode());
    }
}
