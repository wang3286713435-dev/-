package com.zhuoyu.delivery.collaboration.messaging.datahub;

import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.InboxResponse;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.UnreadSummary;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DataHubMessagingController {

    private final DataHubMessagingQuery query;

    public DataHubMessagingController(DataHubMessagingQuery query) {
        this.query = query;
    }

    @GetMapping("/api/core/collaboration/messages/inbox")
    public ResponseEntity<ApiResponse<InboxResponse>> inbox(
        @RequestParam(required = false) String cursor,
        @RequestParam(defaultValue = "20") int limit
    ) {
        return noStore(query.inbox(cursor, limit));
    }

    @GetMapping("/api/core/collaboration/messages/unread-summary")
    public ResponseEntity<ApiResponse<UnreadSummary>> unreadSummary() {
        return noStore(query.unreadSummary());
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
