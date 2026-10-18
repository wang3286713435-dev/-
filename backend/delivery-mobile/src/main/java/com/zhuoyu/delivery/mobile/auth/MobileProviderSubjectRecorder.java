package com.zhuoyu.delivery.mobile.auth;

public interface MobileProviderSubjectRecorder {

    void record(String tenantKey, String subjectHash, Long userId, String providerSubject);

    static MobileProviderSubjectRecorder unavailable() {
        return (tenantKey, subjectHash, userId, providerSubject) -> {
        };
    }
}
