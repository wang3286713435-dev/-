package com.zhuoyu.delivery.mobile.security;

public final class MobileAuthorizationErrorCodes {

    public static final String SESSION_EXPIRED = "MOBILE_AUTH_SESSION_EXPIRED";
    public static final String ACCOUNT_DISABLED = "MOBILE_AUTH_ACCOUNT_DISABLED";
    public static final String PROJECT_ACCESS_REVOKED = "MOBILE_PROJECT_ACCESS_REVOKED";
    public static final String UPLOAD_PERMISSION_REVOKED = "MOBILE_UPLOAD_PERMISSION_REVOKED";
    public static final String PROJECT_INACTIVE = "MOBILE_PROJECT_INACTIVE";

    private MobileAuthorizationErrorCodes() {
    }
}
