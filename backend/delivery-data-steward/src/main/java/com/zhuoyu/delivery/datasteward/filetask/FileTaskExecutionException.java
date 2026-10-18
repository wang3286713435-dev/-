package com.zhuoyu.delivery.datasteward.filetask;

public class FileTaskExecutionException extends RuntimeException {

    private final String errorCode;

    public FileTaskExecutionException(String errorCode, String message) {
        this(errorCode, message, null);
    }

    public FileTaskExecutionException(String errorCode, String message, Throwable cause) {
        super(requireMessage(message), cause);
        if (errorCode == null || errorCode.isBlank() || errorCode.length() > 64) {
            throw new IllegalArgumentException("errorCode must contain 1-64 characters");
        }
        this.errorCode = errorCode;
    }

    public String errorCode() {
        return errorCode;
    }

    private static String requireMessage(String message) {
        if (message == null || message.isBlank() || message.length() > 1000) {
            throw new IllegalArgumentException("message must contain 1-1000 characters");
        }
        return message;
    }
}
