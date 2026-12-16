package com.zhuoyu.delivery.collaboration.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public interface CollaborationModelActivityGateway {

    Page list(long recipientUserId, long projectId, int limit);

    default Page listFileQueue(long recipientUserId, long projectId, int limit) {
        return new Page(Long.toString(projectId), List.of());
    }

    record Item(
        String id,
        String status,
        String title,
        String message,
        String updatedAt,
        @JsonInclude(JsonInclude.Include.ALWAYS) Integer progressPercent
    ) {
    }

    record Page(String projectId, List<Item> items) {
    }
}
