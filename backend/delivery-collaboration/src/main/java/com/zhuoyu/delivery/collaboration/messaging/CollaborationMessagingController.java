package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MentionCandidateListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MentionPage;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MessagePage;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.UnreadSummaryResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationMessagingController {

    private final CollaborationMessagingService service;

    public CollaborationMessagingController(CollaborationMessagingService service) {
        this.service = service;
    }

    @GetMapping("/api/collaboration/projects/{projectId}/conversations")
    public ResponseEntity<ApiResponse<ConversationListResponse>> listCollaborationConversations(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestParam(required = false) String cursor,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return ok(service.listConversations(projectId, workspaceToken, cursor, afterCursor, limit));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/direct-conversations")
    public ResponseEntity<ApiResponse<DirectConversationResponse>> openCollaborationDirectConversation(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestBody DirectConversationRequest request
    ) {
        return ok(service.openDirectConversation(projectId, workspaceToken, request));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages")
    public ResponseEntity<ApiResponse<MessagePage>> listCollaborationMessages(
        @PathVariable Long projectId,
        @PathVariable String conversationId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestParam(required = false) String beforeCursor,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return ok(service.listMessages(
            projectId,
            conversationId,
            workspaceToken,
            beforeCursor,
            afterCursor,
            limit
        ));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages")
    public ResponseEntity<ApiResponse<SendMessageResponse>> sendCollaborationMessage(
        @PathVariable Long projectId,
        @PathVariable String conversationId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestBody SendMessageRequest request
    ) {
        return ok(service.sendMessage(
            projectId,
            conversationId,
            workspaceToken,
            request
        ));
    }

    @PutMapping("/api/collaboration/projects/{projectId}/conversations/{conversationId}/read-position")
    public ResponseEntity<ApiResponse<ReadPositionResponse>> updateCollaborationReadPosition(
        @PathVariable Long projectId,
        @PathVariable String conversationId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestBody ReadPositionRequest request
    ) {
        return ok(service.updateReadPosition(
            projectId,
            conversationId,
            workspaceToken,
            request
        ));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/unread-summary")
    public ResponseEntity<ApiResponse<UnreadSummaryResponse>> getCollaborationUnreadSummary(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return ok(service.getUnreadSummary(projectId, workspaceToken));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/mentions/me")
    public ResponseEntity<ApiResponse<MentionPage>> listCollaborationMentions(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestParam(required = false) String beforeCursor,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return ok(service.listMentions(
            projectId,
            workspaceToken,
            beforeCursor,
            afterCursor,
            limit
        ));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/mention-candidates")
    public ResponseEntity<ApiResponse<MentionCandidateListResponse>> listCollaborationMentionCandidates(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestParam(defaultValue = "") String query,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return ok(service.listMentionCandidates(projectId, workspaceToken, query, limit));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(T body) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(body));
    }
}
