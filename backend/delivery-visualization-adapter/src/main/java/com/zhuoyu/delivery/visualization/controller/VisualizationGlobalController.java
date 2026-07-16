package com.zhuoyu.delivery.visualization.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.visualization.application.VisualizationAdapterApplicationService;
import com.zhuoyu.delivery.visualization.application.GlandarModelOutputAccessService;
import com.zhuoyu.delivery.visualization.dto.VisualizationDtos.GlandarReadyModelProjectResponse;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import com.zhuoyu.delivery.visualization.orchestration.ProviderCapability;
import com.zhuoyu.delivery.visualization.orchestration.ProviderCapabilityRegistry;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewApplicationService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.ContentDisposition;
import org.springframework.core.io.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/visualization-adapter")
public class VisualizationGlobalController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final VisualizationAdapterApplicationService visualizationAdapterApplicationService;
    private final GlandarStationClient glandarStationClient;
    private final ProviderCapabilityRegistry providerCapabilityRegistry;
    private final NativePreviewApplicationService nativePreviewApplicationService;
    private final GlandarModelOutputAccessService modelOutputAccessService;

    public VisualizationGlobalController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        VisualizationAdapterApplicationService visualizationAdapterApplicationService,
        GlandarStationClient glandarStationClient,
        ProviderCapabilityRegistry providerCapabilityRegistry,
        NativePreviewApplicationService nativePreviewApplicationService,
        GlandarModelOutputAccessService modelOutputAccessService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.visualizationAdapterApplicationService = visualizationAdapterApplicationService;
        this.glandarStationClient = glandarStationClient;
        this.providerCapabilityRegistry = providerCapabilityRegistry;
        this.nativePreviewApplicationService = nativePreviewApplicationService;
        this.modelOutputAccessService = modelOutputAccessService;
    }

    @GetMapping("/artifact-access/{ticket}")
    public ResponseEntity<Resource> openArtifact(@PathVariable String ticket) {
        var artifact = nativePreviewApplicationService.openArtifact(ticket);
        ContentDisposition disposition = ContentDisposition.inline()
            .filename(artifact.fileName(), StandardCharsets.UTF_8)
            .build();
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(artifact.contentType()))
            .contentLength(artifact.contentLength())
            .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
            .header("X-Content-Type-Options", "nosniff")
            .header("X-Delivery-Artifact-Access", "PLATFORM_CONTROLLED_TICKET")
            .header("X-Delivery-Ticket-Trace", artifact.traceId())
            .cacheControl(CacheControl.noStore())
            .body(artifact.resource());
    }

    @GetMapping("/providers/capabilities")
    public ApiResponse<List<ProviderCapability>> providerCapabilities() {
        securityPrincipalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(providerCapabilityRegistry.capabilities());
    }

    @GetMapping("/glandar/ready-model-catalog")
    public ApiResponse<List<GlandarReadyModelProjectResponse>> glandarReadyModelCatalog() {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(visualizationAdapterApplicationService.glandarReadyModelCatalog(principal.userId()));
    }

    @GetMapping("/glandar/static/**")
    public ResponseEntity<byte[]> glandarStaticAsset(HttpServletRequest request) {
        String prefix = request.getContextPath() + "/api/visualization-adapter/glandar/static/";
        String requestUri = request.getRequestURI();
        String relativePath = requestUri.startsWith(prefix) ? requestUri.substring(prefix.length()) : "";
        var asset = glandarStationClient.fetchStaticAsset(relativePath);
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(asset.contentType()))
            .cacheControl(CacheControl.noCache())
            .header("X-Content-Type-Options", "nosniff")
            .body(asset.body());
    }

    @GetMapping("/glandar/model-output/{lightweightName}/**")
    public ResponseEntity<byte[]> glandarModelOutputAsset(
        @PathVariable String lightweightName,
        HttpServletRequest request
    ) {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        var access = modelOutputAccessService.authorizeLegacy(principal, lightweightName);
        String fileName = modelOutputPath(request,
            "/api/visualization-adapter/glandar/model-output/" + lightweightName + "/");
        var asset = glandarStationClient.fetchModelOutputAsset(access.lightweightName(), fileName);
        byte[] body = asset.body();
        String range = request.getHeader(HttpHeaders.RANGE);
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
            .body(asset.body());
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
