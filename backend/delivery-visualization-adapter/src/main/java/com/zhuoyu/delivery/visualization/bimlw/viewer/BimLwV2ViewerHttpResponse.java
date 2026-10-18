package com.zhuoyu.delivery.visualization.bimlw.viewer;

import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

public final class BimLwV2ViewerHttpResponse {

    private BimLwV2ViewerHttpResponse() {
    }

    public static ResponseEntity<Resource> content(
        BimLwV2ViewerAccessService.AuthorizedArtifact artifact
    ) {
        var resource = artifact.resource();
        ResponseEntity.BodyBuilder response = ResponseEntity
            .status(artifact.partial() ? 206 : 200)
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(resource.contentType()))
            .contentLength(resource.contentLength())
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .header("X-Content-Type-Options", "nosniff")
            .header("X-Accel-Buffering", "no")
            .header("Referrer-Policy", "no-referrer");
        if (artifact.partial()) {
            long end = resource.offset() + resource.contentLength() - 1L;
            response.header(
                HttpHeaders.CONTENT_RANGE,
                "bytes " + resource.offset() + "-" + end + "/" + resource.totalLength()
            );
        }
        return response.body(resource.resource());
    }

    public static ResponseEntity<Void> head(
        BimLwV2ViewerAccessService.ArtifactProbe artifact
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(artifact.contentType()))
            .contentLength(artifact.totalLength())
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .header("X-Content-Type-Options", "nosniff")
            .header("Referrer-Policy", "no-referrer")
            .build();
    }
}
