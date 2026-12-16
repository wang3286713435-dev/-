package com.zhuoyu.delivery.collaboration.file;

public interface TemporaryIfcIntranetGuard {

    void requireAllowedOnPublicRoute(Long projectId, String sessionId, int entryOrdinal);
}
