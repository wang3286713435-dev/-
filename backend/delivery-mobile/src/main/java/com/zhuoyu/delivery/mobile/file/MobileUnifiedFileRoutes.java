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
    public static final String THUMBNAIL_TICKET =
        FILE_DETAIL + "/thumbnail-tickets";
    public static final String THUMBNAIL_CONTENT =
        FILE_DETAIL + "/thumbnail-content/{ticket}";
    public static final String CONTENT =
        "/api/mobile/v1/file-content/{ticket}";
    public static final String FILE_DELIVERY_PREPARATIONS =
        FILE_DETAIL + "/delivery-preparations";
    public static final String FILE_DELIVERY_PREPARATION =
        PROJECT_FILES + "/delivery-preparations/{preparationId}";
    public static final String FILE_DELIVERY_DOWNLOAD_SESSION =
        FILE_DETAIL + "/delivery-download-sessions";
    public static final String FILE_DOWNLOAD_DECISION =
        FILE_DETAIL + "/download-decisions";
    public static final String FILE_REVISION_DOWNLOAD_DECISION =
        FILE_DETAIL + "/revisions/{revisionId}/download-decisions";
    public static final String FILE_SHARES = FILE_DETAIL + "/shares";
    public static final String FILE_SHARE_RESOLVE = FILE_DETAIL + "/shares:resolve";
    public static final String FILE_SHARE = PROJECT_FILES + "/shares/{shareId}";
    public static final String FILE_SHARE_RENEW = FILE_SHARE + ":renew";
    public static final String FILE_SHARE_REVOKE = FILE_SHARE + ":revoke";
    public static final String FILE_SHARE_RETRY_PREPARATION =
        FILE_SHARE + ":retry-preparation";

    private MobileUnifiedFileRoutes() {
    }
}
