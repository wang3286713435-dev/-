package com.zhuoyu.delivery.collaboration.file;

import java.util.List;

public interface CollaborationUploadNotificationsGateway {

    Page list(Long recipient, Long project, boolean unreadOnly, int limit);

    long unreadCount(Long recipient, Long project);

    void markRead(Long recipient, Long project, Long id);

    record Item(String id, String title, String message, String createdAt, String readAt) {
    }

    record Page(List<Item> items, long unreadCount) {
    }

    record Count(long unreadCount) {
    }
}
