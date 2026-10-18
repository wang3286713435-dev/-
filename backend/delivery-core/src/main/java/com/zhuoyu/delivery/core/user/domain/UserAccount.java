package com.zhuoyu.delivery.core.user.domain;

public record UserAccount(
    Long id,
    String username,
    String passwordHash,
    String displayName,
    String status,
    UserAccountType accountType,
    String phoneNumber,
    String departmentName,
    java.time.Instant lastLoginAt,
    Long authVersion
) {
    public UserAccount(
        Long id,
        String username,
        String passwordHash,
        String displayName,
        String status,
        UserAccountType accountType,
        String phoneNumber,
        String departmentName,
        java.time.Instant lastLoginAt
    ) {
        this(
            id,
            username,
            passwordHash,
            displayName,
            status,
            accountType,
            phoneNumber,
            departmentName,
            lastLoginAt,
            1L
        );
    }

    public UserAccount(
        Long id,
        String username,
        String passwordHash,
        String displayName,
        String status,
        String phoneNumber,
        String departmentName,
        java.time.Instant lastLoginAt
    ) {
        this(
            id,
            username,
            passwordHash,
            displayName,
            status,
            UserAccountType.COMPANY,
            phoneNumber,
            departmentName,
            lastLoginAt,
            1L
        );
    }
}
