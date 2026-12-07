package com.springairag.core.service;

import com.springairag.core.entity.AssistantProfileEntity;
import com.springairag.core.entity.PinRole;
import com.springairag.core.entity.ProfilePinnedDocumentEntity;
import com.springairag.core.repository.AssistantProfileRepository;
import com.springairag.core.repository.ProfilePinnedDocumentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.config.RagProperties;
import com.springairag.core.entity.RagDocument;
import com.springairag.core.exception.RagException;
import com.springairag.core.repository.RagDocumentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@DisplayName("AssistantProfileService CRUD & Runtime Pinned ACL Tests (WP1+WP2)")
class AssistantProfileServiceTest {

    @Test
    @DisplayName("Enforces optimistic locking version conflict on update")
    void enforcesOptimisticLockVersionConflict() {
        AssistantProfileRepository profileRepo = Mockito.mock(AssistantProfileRepository.class);
        ProfilePinnedDocumentRepository pinnedRepo = Mockito.mock(ProfilePinnedDocumentRepository.class);
        RagDocumentRepository docRepo = Mockito.mock(RagDocumentRepository.class);
        RagProperties props = new RagProperties();
        props.getAssistantProfiles().setEnabled(true);

        AssistantProfileEntity existing = new AssistantProfileEntity();
        existing.setId(1L);
        existing.setProfileKey("twin-ludi");
        existing.setVersion(3L);
        when(profileRepo.findByProfileKey("twin-ludi")).thenReturn(Optional.of(existing));

        AssistantProfileService service = new AssistantProfileService(
                profileRepo, pinnedRepo, docRepo, props, new ObjectMapper());

        assertThrows(RagException.class, () -> service.updateProfile("twin-ludi",
                new AssistantProfileService.UpsertProfileRequest(
                        "twin-ludi", "Ludi", null, "Prompt", List.of("kb"),
                        "KNOWLEDGE", null, Map.of(), Map.of(), true, true, true, 2L)));
    }

    @Test
    @DisplayName("Runtime resolution filters out soft-deleted docs and docs outside allowedCollectionIds")
    void filtersSoftDeletedAndUnauthorizedPinnedDocs() {
        AssistantProfileRepository profileRepo = Mockito.mock(AssistantProfileRepository.class);
        ProfilePinnedDocumentRepository pinnedRepo = Mockito.mock(ProfilePinnedDocumentRepository.class);
        RagDocumentRepository docRepo = Mockito.mock(RagDocumentRepository.class);
        RagProperties props = new RagProperties();
        props.getAssistantProfiles().setEnabled(true);

        AssistantProfileEntity profile = new AssistantProfileEntity();
        profile.setId(7L);
        profile.setProfileKey("twin-ludi");
        profile.setSystemPrompt("你是路迪的数字分身。");
        profile.setEnabled(true);
        profile.setAttributionGuardEnabled(true);
        when(profileRepo.findByProfileKeyAndEnabledTrue("twin-ludi")).thenReturn(Optional.of(profile));

        ProfilePinnedDocumentEntity pinAllowed = new ProfilePinnedDocumentEntity();
        pinAllowed.setDocumentId(101L);
        pinAllowed.setPinRole(PinRole.GUARDRAIL);
        pinAllowed.setEnabled(true);

        ProfilePinnedDocumentEntity pinUnauthorized = new ProfilePinnedDocumentEntity();
        pinUnauthorized.setDocumentId(102L);
        pinUnauthorized.setPinRole(PinRole.PERSONA);
        pinUnauthorized.setEnabled(true);

        ProfilePinnedDocumentEntity pinDeleted = new ProfilePinnedDocumentEntity();
        pinDeleted.setDocumentId(103L);
        pinDeleted.setPinRole(PinRole.STATE);
        pinDeleted.setEnabled(true);

        when(pinnedRepo.findAllByProfileIdAndEnabledTrueOrderBySortOrderAscIdAsc(7L))
                .thenReturn(List.of(pinAllowed, pinUnauthorized, pinDeleted));

        RagDocument d1 = new RagDocument();
        d1.setId(101L);
        d1.setCollectionId(10L);
        d1.setTitle("guardrails.md");
        d1.setContent("绝不编造观点");
        d1.setEnabled(true);

        RagDocument d2 = new RagDocument();
        d2.setId(102L);
        d2.setCollectionId(99L); // Outside allowed ACL
        d2.setTitle("secret.md");
        d2.setContent("机密内容");
        d2.setEnabled(true);

        RagDocument d3 = new RagDocument();
        d3.setId(103L);
        d3.setCollectionId(10L);
        d3.setTitle("old-state.md");
        d3.setContent("已删除状态");
        d3.setSourceDeletedAt(java.time.LocalDateTime.now());
        d3.setEnabled(true);

        when(docRepo.findById(101L)).thenReturn(Optional.of(d1));
        when(docRepo.findById(102L)).thenReturn(Optional.of(d2));
        when(docRepo.findById(103L)).thenReturn(Optional.of(d3));

        AssistantProfileService service = new AssistantProfileService(
                profileRepo, pinnedRepo, docRepo, props, new ObjectMapper());

        Optional<AssistantProfileService.RuntimeProfileContext> ctx =
                service.resolveRuntimeContext("twin-ludi", "Base", Set.of(10L));

        assertTrue(ctx.isPresent());
        assertEquals(1, ctx.get().budgetPlan().sections().size());
        assertEquals(101L, ctx.get().budgetPlan().sections().getFirst().documentId());
        assertTrue(ctx.get().budgetPlan().assembledPinnedPrompt().contains("绝不编造观点"));
        assertTrue(!ctx.get().budgetPlan().assembledPinnedPrompt().contains("机密内容"));
        assertTrue(!ctx.get().budgetPlan().assembledPinnedPrompt().contains("已删除状态"));
    }
}
