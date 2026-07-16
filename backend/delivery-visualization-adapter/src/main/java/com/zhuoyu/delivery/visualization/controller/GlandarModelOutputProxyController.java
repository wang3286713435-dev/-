package com.zhuoyu.delivery.visualization.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.visualization.application.GlandarModelOutputAccessService;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/Tools/output/model")
public class GlandarModelOutputProxyController {

    private final GlandarStationClient glandarStationClient;
    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final GlandarModelOutputAccessService accessService;

    public GlandarModelOutputProxyController(
        GlandarStationClient glandarStationClient,
        SecurityPrincipalAccessor securityPrincipalAccessor,
        GlandarModelOutputAccessService accessService
    ) {
        this.glandarStationClient = glandarStationClient;
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.accessService = accessService;
    }

    @GetMapping("/{lightweightName}/**")
    public ResponseEntity<byte[]> glandarModelOutputAsset(
        @PathVariable String lightweightName,
        HttpServletRequest request
    ) {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        var access = accessService.authorizeLegacy(principal, lightweightName);
        String fileName = modelOutputPath(request, "/Tools/output/model/" + lightweightName + "/");
        var asset = glandarStationClient.fetchModelOutputAsset(access.lightweightName(), fileName);
        return modelOutputResponse(asset, request.getHeader(HttpHeaders.RANGE));
    }

    private String modelOutputPath(HttpServletRequest request, String prefix) {
        String requestUri = request.getRequestURI();
        String contextPrefix = request.getContextPath() + prefix;
        String value = requestUri.startsWith(contextPrefix)
            ? requestUri.substring(contextPrefix.length())
            : "root.glt";
        if (value.isBlank()) {
            return "root.glt";
        }
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private ResponseEntity<byte[]> modelOutputResponse(
        GlandarStationClient.ModelOutputAssetResult asset,
        String range
    ) {
        byte[] body = asset.body();
        if (range != null && range.startsWith("bytes=")) {
            long[] bounds = parseSingleRange(range, body.length);
            if (bounds != null) {
                int start = (int) bounds[0];
                int end = (int) bounds[1];
                byte[] partial = Arrays.copyOfRange(body, start, end + 1);
                return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                    .contentType(MediaType.parseMediaType(asset.contentType()))
                    .cacheControl(CacheControl.noCache())
                    .header("Accept-Ranges", "bytes")
                    .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + body.length)
                    .header(HttpHeaders.CONTENT_DISPOSITION, inlineDisposition(asset.fileName()))
                    .header("X-Content-Type-Options", "nosniff")
                    .contentLength(partial.length)
                    .body(partial);
            }
        }
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(asset.contentType()))
            .cacheControl(CacheControl.noCache())
            .header("Accept-Ranges", "bytes")
            .header(HttpHeaders.CONTENT_DISPOSITION, inlineDisposition(asset.fileName()))
            .header("X-Content-Type-Options", "nosniff")
            .contentLength(body.length)
            .body(body);
    }

    private long[] parseSingleRange(String range, int length) {
        try {
            String spec = range.substring("bytes=".length()).split(",", 2)[0].trim();
            String[] parts = spec.split("-", 2);
            long start = parts[0].isBlank() ? 0 : Long.parseLong(parts[0]);
            long end = parts.length < 2 || parts[1].isBlank() ? length - 1L : Long.parseLong(parts[1]);
            if (start < 0 || end < start || start >= length) {
                return null;
            }
            return new long[] { start, Math.min(end, length - 1L) };
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private String inlineDisposition(String fileName) {
        String safeName = fileName == null ? "model-output.bin" : fileName.replace("\"", "");
        String encoded = java.net.URLEncoder.encode(safeName, StandardCharsets.UTF_8).replace("+", "%20");
        return "inline; filename=\"" + safeName + "\"; filename*=UTF-8''" + encoded;
    }
}
