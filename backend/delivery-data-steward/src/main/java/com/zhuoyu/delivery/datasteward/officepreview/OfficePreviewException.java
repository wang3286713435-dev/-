package com.zhuoyu.delivery.datasteward.officepreview;

/** Only stable reason codes leave the converter; process output and paths remain private. */
public final class OfficePreviewException extends RuntimeException {
    public OfficePreviewException(String code) { super(code); }
}
