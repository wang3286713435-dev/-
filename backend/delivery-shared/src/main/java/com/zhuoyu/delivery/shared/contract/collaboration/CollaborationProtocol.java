package com.zhuoyu.delivery.shared.contract.collaboration;

import java.util.Set;
import java.util.regex.Pattern;

public final class CollaborationProtocol {

    public static final String SESSION_HEADER = "X-Collaboration-Session";
    public static final String UPLOAD_TICKET_HEADER = "X-Collaboration-Upload-Ticket";
    public static final String RANGE_HEADER = "Range";
    public static final String CONTENT_RANGE_HEADER = "Content-Range";
    public static final String ACCEPT_RANGES_HEADER = "Accept-Ranges";
    public static final String ASSET_CONTENT_PATH = "/api/collaboration/asset-content/{handle}";
    public static final String VIEWER_CONTENT_PATH = "/api/collaboration/viewer-assets/{handle}/...";
    public static final String BUSINESS_VERSION_CONFLICT = "COLLAB_BUSINESS_VERSION_CONFLICT";
    public static final long MAX_MODEL_UPLOAD_BYTES = 2L * 1024 * 1024 * 1024;
    public static final Pattern SHA256_CHECKSUM = Pattern.compile("(?i)^(?:sha256:)?[0-9a-f]{64}$");
    public static final Set<String> ALLOWED_MODEL_CONTENT_TYPES = Set.of(
        "application/octet-stream",
        "application/x-rvt",
        "application/x-ifc",
        "model/ifc",
        "model/gltf-binary",
        "model/gltf+json"
    );
    public static final Set<String> LOG_REDACTED_HEADERS = Set.of(
        SESSION_HEADER,
        UPLOAD_TICKET_HEADER,
        "Authorization",
        "Cookie",
        "Set-Cookie"
    );

    private CollaborationProtocol() {
    }

    public static boolean isValidChecksum(String checksum) {
        return checksum != null && SHA256_CHECKSUM.matcher(checksum).matches();
    }
}
