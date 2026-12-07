package com.springairag.core.controller;

import com.springairag.core.service.AssistantProfileService;
import com.springairag.core.security.ApiRoutePolicy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Assistant Profile & Pinned Documents 管理控制器（WP1）。
 *
 * <p>受 {@code rag.assistant-profiles.enabled=true} 控制，默认关闭；
 * 显式声明 {@link ApiRoutePolicy} 满足启动期路由自检。</p>
 */
@RestController
@ApiRoutePolicy(access = ApiRoutePolicy.Access.MANAGEMENT)
@RequestMapping("/api/v1/rag/assistant-profiles")
@ConditionalOnProperty(
        prefix = "rag.assistant-profiles",
        name = "enabled",
        havingValue = "true")
public class AssistantProfileController {

    private final AssistantProfileService profileService;

    public AssistantProfileController(AssistantProfileService profileService) {
        this.profileService = profileService;
    }

    @GetMapping
    public List<AssistantProfileService.ProfileView> list() {
        return profileService.listProfiles();
    }

    @GetMapping("/{profileKey}")
    public AssistantProfileService.ProfileView get(@PathVariable String profileKey) {
        return profileService.getProfile(profileKey);
    }

    @PostMapping
    public ResponseEntity<AssistantProfileService.ProfileView> create(
            @RequestBody AssistantProfileService.UpsertProfileRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(profileService.createProfile(request));
    }

    @PutMapping("/{profileKey}")
    public AssistantProfileService.ProfileView update(
            @PathVariable String profileKey,
            @RequestBody AssistantProfileService.UpsertProfileRequest request) {
        return profileService.updateProfile(profileKey, request);
    }

    @DeleteMapping("/{profileKey}")
    public ResponseEntity<Void> delete(@PathVariable String profileKey) {
        profileService.deleteProfile(profileKey);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{profileKey}/pinned-documents")
    public ResponseEntity<AssistantProfileService.PinnedDocumentView> upsertPinned(
            @PathVariable String profileKey,
            @RequestBody AssistantProfileService.PinDocumentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(profileService.upsertPinnedDocument(profileKey, request));
    }

    @DeleteMapping("/{profileKey}/pinned-documents/{documentId}")
    public ResponseEntity<Void> removePinned(
            @PathVariable String profileKey,
            @PathVariable Long documentId) {
        profileService.removePinnedDocument(profileKey, documentId);
        return ResponseEntity.noContent().build();
    }
}
