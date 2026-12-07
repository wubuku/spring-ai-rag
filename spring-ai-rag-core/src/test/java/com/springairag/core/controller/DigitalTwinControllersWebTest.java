package com.springairag.core.controller;

import com.springairag.core.security.ApiRoutePolicy;
import com.springairag.core.service.AssistantProfileService;
import com.springairag.core.service.DocumentImportJobService;
import com.springairag.core.service.EmbedWidgetPublicFacade;
import com.springairag.core.service.EmbedWidgetService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Digital Twin Controllers HTTP Contract & Route Policy Tests (WP1/WP6/WP7)")
class DigitalTwinControllersWebTest {

    @Test
    @DisplayName("All new /api/** controllers declare @ApiRoutePolicy while /public/widgets/** stays outside /api/**")
    void verifiesRoutePolicyAnnotations() {
        ApiRoutePolicy profilePolicy = AssistantProfileController.class.getAnnotation(ApiRoutePolicy.class);
        assertNotNull(profilePolicy);
        assertEquals(ApiRoutePolicy.Access.MANAGEMENT, profilePolicy.access());

        ApiRoutePolicy importPolicy = DocumentImportJobController.class.getAnnotation(ApiRoutePolicy.class);
        assertNotNull(importPolicy);
        assertEquals(ApiRoutePolicy.Access.METHOD_DEFAULT, importPolicy.access());

        ApiRoutePolicy widgetAdminPolicy = EmbedWidgetAdminController.class.getAnnotation(ApiRoutePolicy.class);
        assertNotNull(widgetAdminPolicy);
        assertEquals(ApiRoutePolicy.Access.MANAGEMENT, widgetAdminPolicy.access());

        assertNull(EmbedWidgetPublicController.class.getAnnotation(ApiRoutePolicy.class));
    }

    @Test
    @DisplayName("AssistantProfileController serves list/create/delete HTTP contract")
    void assistantProfileHttpContract() throws Exception {
        AssistantProfileService svc = Mockito.mock(AssistantProfileService.class);
        AssistantProfileService.ProfileView view = new AssistantProfileService.ProfileView(
                1L, "twin-ludi", "Ludi Twin", "desc", "prompt", List.of("ludi-kb"),
                com.springairag.api.enums.ChatMode.KNOWLEDGE, null, Map.of(), Map.of(),
                true, true, true, 0L, Instant.now(), Instant.now(), List.of());
        when(svc.listProfiles()).thenReturn(List.of(view));
        when(svc.createProfile(any())).thenReturn(view);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AssistantProfileController(svc)).build();
        mvc.perform(get("/api/v1/rag/assistant-profiles"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].profileKey").value("twin-ludi"));

        mvc.perform(post("/api/v1/rag/assistant-profiles")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profileKey\":\"twin-ludi\",\"displayName\":\"Ludi Twin\",\"systemPrompt\":\"prompt\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.profileKey").value("twin-ludi"));

        mvc.perform(delete("/api/v1/rag/assistant-profiles/twin-ludi"))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("DocumentImportJobController returns 202 Accepted on multipart upload")
    void importJobHttpContract() throws Exception {
        DocumentImportJobService svc = Mockito.mock(DocumentImportJobService.class);
        DocumentImportJobService.JobView job = new DocumentImportJobService.JobView(
                "imp-123", "books", "ns", "ext-1", "scan.pdf", "abc", 1024L,
                "AUTO", "QUEUED", 0, null, null, null, null, 0, Instant.now(), Instant.now());
        when(svc.enqueue(eq("books"), eq("scan.pdf"), any(), any(), any(), any(), any())).thenReturn(job);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DocumentImportJobController(svc)).build();
        MockMultipartFile file = new MockMultipartFile("file", "scan.pdf", "application/pdf", "%PDF-1.4".getBytes());
        mvc.perform(multipart("/api/v1/rag/documents/import-jobs").file(file).param("collectionKey", "books"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobUuid").value("imp-123"))
                .andExpect(jsonPath("$.status").value("QUEUED"));
    }

    @Test
    @DisplayName("EmbedWidgetPublicController forwards Origin and returns 403/200 from facade")
    void publicWidgetHttpContract() throws Exception {
        EmbedWidgetPublicFacade facade = Mockito.mock(EmbedWidgetPublicFacade.class);
        when(facade.getPublicConfig("wgt-ludi", "https://evil.invalid"))
                .thenReturn((ResponseEntity) ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "origin_not_allowed")));
        when(facade.chat(eq("wgt-ludi"), eq("https://ok.invalid"), eq("你好"), any(), any()))
                .thenReturn((ResponseEntity) ResponseEntity.ok(Map.of("answer", "你好，我是数字分身", "disclaimer", "AI")));

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new EmbedWidgetPublicController(facade)).build();
        mvc.perform(get("/public/widgets/wgt-ludi/config").header("Origin", "https://evil.invalid"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));

        mvc.perform(post("/public/widgets/wgt-ludi/chat")
                        .header("Origin", "https://ok.invalid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"你好\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("你好，我是数字分身"));
    }
}
