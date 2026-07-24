package com.zhuoyu.delivery.mobile.file;

public final class MobileUnifiedFileRoutes {

    public static final String PROJECT_FILES =
        "/api/mobile/v1/projects/{projectId}/files-v2";
    public static final String ROOT = PROJECT_FILES + "/root";
    public static final String DIRECTORY_ENTRIES =
        PROJECT_FILES + "/directories/{directoryId}/entries";
    public static final String SEARCH = PROJECT_FILES + "/search";
    public static final String FILE_DETAIL = PROJECT_FILES + "/files/{fileId}";

    public static final String CURRENT_PREVIEW_TICKET =
        FILE_DETAIL + "/preview-tickets";
    public static final String CURRENT_DOWNLOAD_TICKET =
        FILE_DETAIL + "/download-tickets";
    public static final String REVISION_PREVIEW_TICKET =
        FILE_DETAIL + "/revisions/{revisionId}/preview-tickets";
    public static final String REVISION_DOWNLOAD_TICKET =
        FILE_DETAIL + "/revisions/{revisionId}/download-tickets";
    public static final String CONTENT =
        "/api/mobile/v1/file-content/{ticket}";

    private MobileUnifiedFileRoutes() {
    }
}
