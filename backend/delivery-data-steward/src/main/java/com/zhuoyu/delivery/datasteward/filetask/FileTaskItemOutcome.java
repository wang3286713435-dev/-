package com.zhuoyu.delivery.datasteward.filetask;

import java.util.Objects;

public record FileTaskItemOutcome(
    FileTaskStore.ItemResult result,
    String errorCode,
    String errorMessage
) {

    public FileTaskItemOutcome {
        boolean succeeded = result != null;
        boolean failed = errorCode != null && !errorCode.isBlank();
        if (succeeded == failed) {
            throw new IllegalArgumentException("item outcome must be either succeeded or failed");
        }
        if (errorCode != null && errorCode.length() > 64) {
            throw new IllegalArgumentException("errorCode must contain at most 64 characters");
        }
        if (errorMessage != null && errorMessage.length() > 1000) {
            throw new IllegalArgumentException("errorMessage must contain at most 1000 characters");
        }
    }

    public static FileTaskItemOutcome succeeded(FileTaskStore.ItemResult result) {
        return new FileTaskItemOutcome(Objects.requireNonNull(result, "result"), null, null);
    }

    public static FileTaskItemOutcome failed(String errorCode, String errorMessage) {
        return new FileTaskItemOutcome(null, errorCode, errorMessage);
    }

    public boolean succeeded() {
        return result != null;
    }
}
