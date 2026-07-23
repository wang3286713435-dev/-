package com.zhuoyu.delivery.shared.contract.file;

public enum FileAction {
    VIEW,
    PREVIEW,
    DOWNLOAD,
    CREATE_DIR,
    UPLOAD,
    UPLOAD_VERSION,
    COPY,
    MOVE,
    RENAME,
    SWITCH_CURRENT,
    TRASH,
    RESTORE,
    ZIP;

    public String permissionCode() {
        return "FILE:" + name();
    }
}
