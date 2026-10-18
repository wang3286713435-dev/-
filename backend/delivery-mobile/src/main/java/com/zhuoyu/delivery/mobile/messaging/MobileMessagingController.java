package com.zhuoyu.delivery.mobile.messaging;

import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MentionCandidateListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MessagePage;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageResponse;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.InboxResponse;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.MentionPage;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.NotificationPreferenceRequest;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.NotificationStatus;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.UnreadSummaryResponse;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MobileMessagingController {

    private final MobileFeatureGate features;
    private final MobilePrincipalAccessor principals;
    private final MobileMessagingService service;

    public MobileMessagingController(
        MobileFeatureGate features,
        MobilePrincipalAccessor principals,
        MobileMessagingService service
    ) {
        this.features = features;
        this.principals = principals;
        this.service = service;
    }

    @GetMapping(MobileMessagingRoutes.INBOX)
    public ResponseEntity<ApiResponse<InboxResponse>> listMobileMessagingInbox(
        @RequestParam(required = false) String cursor,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return noStore(service.inbox(current(), cursor, afterCursor, limit));
    }

    @GetMapping(MobileMessagingRoutes.UNREAD_SUMMARY)
    public ResponseEntity<ApiResponse<UnreadSummaryResponse>>
    getMobileMessagingUnreadSummary() {
        return noStore(service.unreadSummary(current()));
    }

    @GetMapping(MobileMessagingRoutes.MENTIONS)
    public ResponseEntity<ApiResponse<MentionPage>> listMobileMessagingMentions(
        @RequestParam(required = false) String cursor,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return noStore(service.mentions(current(), cursor, afterCursor, limit));
    }

    @GetMapping(MobileMessagingRoutes.NOTIFICATION_PREFERENCE)
    public ResponseEntity<ApiResponse<NotificationStatus>>
    getMobileMessagingNotificationPreference() {
        return noStore(service.notificationPreference(current()));
    }

    @PutMapping(MobileMessagingRoutes.NOTIFICATION_PREFERENCE)
    public ResponseEntity<ApiResponse<NotificationStatus>>
    updateMobileMessagingNotificationPreference(
        @Valid @RequestBody NotificationPreferenceRequest request
    ) {
        return noStore(service.updateNotificationPreference(current(), request));
    }

    @GetMapping(MobileMessagingRoutes.PROJECT_CONVERSATIONS)
    public ResponseEntity<ApiResponse<ConversationListResponse>>
    listMobileProjectConversations(
        @PathVariable Long projectId,
        @RequestParam(required = false) String cursor,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return noStore(service.listConversations(
            current(),
            projectId,
            cursor,
            afterCursor,
            limit
        ));
    }

    @PostMapping(MobileMessagingRoutes.PROJECT_DIRECT_CONVERSATIONS)
    public ResponseEntity<ApiResponse<DirectConversationResponse>>
    openMobileDirectConversation(
        @PathVariable Long projectId,
        @Valid @RequestBody DirectConversationRequest request
    ) {
        return noStore(service.openDirectConversation(current(), projectId, request));
    }

    @GetMapping(MobileMessagingRoutes.PROJECT_MESSAGES)
    public ResponseEntity<ApiResponse<MessagePage>> listMobileConversationMessages(
        @PathVariable Long projectId,
        @PathVariable String conversationId,
        @RequestParam(required = false) String beforeCursor,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return noStore(service.listMessages(
            current(),
            projectId,
            conversationId,
            beforeCursor,
            afterCursor,
            limit
        ));
    }

    @PostMapping(MobileMessagingRoutes.PROJECT_MESSAGES)
    public ResponseEntity<ApiResponse<SendMessageResponse>>
    sendMobileConversationMessage(
        @PathVariable Long projectId,
        @PathVariable String conversationId,
        @Valid @RequestBody SendMessageRequest request
    ) {
        return noStore(service.sendMessage(
            current(),
            projectId,
            conversationId,
            request
        ));
    }

    @PutMapping(MobileMessagingRoutes.PROJECT_READ_POSITION)
    public ResponseEntity<ApiResponse<ReadPositionResponse>>
    updateMobileConversationReadPosition(
        @PathVariable Long projectId,
        @PathVariable String conversationId,
        @Valid @RequestBody ReadPositionRequest request
    ) {
        return noStore(service.updateReadPosition(
            current(),
            projectId,
            conversationId,
            request
        ));
    }

    @GetMapping(MobileMessagingRoutes.PROJECT_MENTION_CANDIDATES)
    public ResponseEntity<ApiResponse<MentionCandidateListResponse>>
    listMobileMentionCandidates(
        @PathVariable Long projectId,
        @RequestParam(defaultValue = "") String q,
        @RequestParam(defaultValue = "30") int limit
    ) {
        return noStore(service.listMentionCandidates(current(), projectId, q, limit));
    }

    private CurrentMobileSession current() {
        features.requireMobile();
        return principals.requireCurrent();
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
