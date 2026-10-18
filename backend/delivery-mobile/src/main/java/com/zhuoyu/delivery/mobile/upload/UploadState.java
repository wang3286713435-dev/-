package com.zhuoyu.delivery.mobile.upload;

/**
 * Mobile upload workflow state.
 *
 * <p>This contract belongs to the mobile API and must not depend on a removed
 * storage implementation package.</p>
 */
public enum UploadState {
    UPLOADING,
    SCANNING,
    AVAILABLE,
    REJECTED
}
