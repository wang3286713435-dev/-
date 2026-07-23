package com.zhuoyu.delivery.mobile.api;

public enum AuthState {
    AUTHENTICATED,
    PHONE_BINDING_REQUIRED,
    REGISTRATION_REQUIRED,
    APPROVAL_PENDING,
    REJECTED,
    ACCOUNT_DISABLED
}
