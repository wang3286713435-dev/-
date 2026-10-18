package com.zhuoyu.delivery.visualization.orchestration;

import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository.LightweightJobRecord;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class PreviewOrchestrationService {

    private final FileResourceApplicationService fileResourceApplicationService;
    private final LightweightJobRepository lightweightJobRepository;
    private final ProviderCapabilityRegistry providerCapabilityRegistry;

    public PreviewOrchestrationService(
        FileResourceApplicationService fileResourceApplicationService,
        LightweightJobRepository lightweightJobRepository,
        ProviderCapabilityRegistry providerCapabilityRegistry
    ) {
        this.fileResourceApplicationService = fileResourceApplicationService;
        this.lightweightJobRepository = lightweightJobRepository;
        this.providerCapabilityRegistry = providerCapabilityRegistry;
    }

    public PreviewOptionsResponse previewOptions(Long projectId, Long fileId) {
        var file = fileResourceApplicationService.requireFile(projectId, fileId);
        String extension = sourceExtension(file.originalName());
        boolean historicalLegacyReady = lightweightJobRepository.findLatest(projectId, fileId)
            .filter(this::isReadyLegacyJob)
            .isPresent();

        return new PreviewOptionsResponse(projectId, fileId, extension,
            optionsFor(extension, historicalLegacyReady));
    }

    private List<PreviewOption> optionsFor(String extension, boolean historicalLegacyReady) {
        return switch (extension) {
            case "GLB", "GLTF" -> List.of(
                available(PreviewProfile.QUICK_3D, true,
                    List.of(PreviewProviderId.NATIVE_GLTF), null, false,
                    "已对象化 GLB 与自包含 GLTF 可准备原生 QUICK_3D 预览。"),
                planned(PreviewProfile.THUMBNAIL, false,
                    List.of(PreviewProviderId.BLENDER), null, false,
                    "Blender 缩略图辅助路线已规划，LW0 不安装或调用 Blender。")
            );
            case "IFC" -> List.of(
                planned(PreviewProfile.IFC_BIM, true,
                    List.of(PreviewProviderId.OPEN_IFC), PreviewProfile.LEGACY_BIM, true,
                    "Open IFC 构件级 BIM 主路线已规划，LW0 尚未接入引擎。"),
                legacyOption(false, historicalLegacyReady)
            );
            case "OBJ", "FBX", "STL" -> List.of(
                blenderOption()
            );
            case "RVT" -> List.of(
                planned(PreviewProfile.IFC_BIM, true,
                    List.of(PreviewProviderId.REVIT_BRIDGE, PreviewProviderId.OPEN_IFC),
                    PreviewProfile.LEGACY_BIM, true,
                    "RVT 计划经 Revit Bridge 受控导出 IFC，再由 Open IFC 提供 BIM 预览；LW0 不执行转换。"),
                legacyOption(false, historicalLegacyReady)
            );
            case "NWD", "NWC" -> List.of(legacyOption(false, historicalLegacyReady));
            case "DWG", "DXF" -> List.of(unsupported(
                "二维 CAD 预览需要独立方案，本批不读取图纸正文或启动转换。"));
            default -> List.of(unsupported(
                "当前格式尚无轻量化预览路线，LW0 仅返回能力判断。"));
        };
    }

    private PreviewOption planned(
        PreviewProfile profile,
        boolean recommended,
        List<PreviewProviderId> providers,
        PreviewProfile fallbackProfile,
        boolean componentDataExpected,
        String reason
    ) {
        return new PreviewOption(profile, PreviewOptionAvailability.PLANNED, recommended,
            providers, fallbackProfile, componentDataExpected, reason);
    }

    private PreviewOption available(
        PreviewProfile profile,
        boolean recommended,
        List<PreviewProviderId> providers,
        PreviewProfile fallbackProfile,
        boolean componentDataExpected,
        String reason
    ) {
        return new PreviewOption(profile, PreviewOptionAvailability.AVAILABLE, recommended,
            providers, fallbackProfile, componentDataExpected, reason);
    }

    private PreviewOption legacyOption(boolean recommended, boolean historicalLegacyReady) {
        PreviewOptionAvailability availability = historicalLegacyReady
            || providerCapabilityRegistry.legacyState() == ProviderImplementationState.LEGACY_CONFIGURED
            ? PreviewOptionAvailability.LEGACY_AVAILABLE
            : PreviewOptionAvailability.LEGACY_UNAVAILABLE;
        String reason = historicalLegacyReady
            ? "该文件已有 READY 的葛兰岱尔历史产物，可继续兼容访问；新任务仍不默认走旧引擎。"
            : availability == PreviewOptionAvailability.LEGACY_AVAILABLE
                ? "葛兰岱尔旧引擎配置齐全，仅作为过渡兼容路线，不是新任务默认路线。"
                : "葛兰岱尔旧引擎未配置完整，仅保留历史兼容契约。";
        return new PreviewOption(PreviewProfile.LEGACY_BIM, availability, recommended,
            List.of(PreviewProviderId.GLANDAR_LEGACY), null, true, reason);
    }

    private PreviewOption blenderOption() {
        boolean available = providerCapabilityRegistry.blenderState() == ProviderImplementationState.AVAILABLE;
        return new PreviewOption(PreviewProfile.QUICK_3D,
            available ? PreviewOptionAvailability.AVAILABLE : PreviewOptionAvailability.UNAVAILABLE,
            true, List.of(PreviewProviderId.BLENDER), null, false,
            available
                ? "Blender worker 可生成快速预览和缩略图；结果仅为低精度几何。"
                : "Blender worker 尚未配置，当前不会创建转换任务或假 READY 产物。");
    }

    private PreviewOption unsupported(String reason) {
        return new PreviewOption(PreviewProfile.QUICK_3D, PreviewOptionAvailability.UNSUPPORTED,
            false, List.of(), null, false, reason);
    }

    private boolean isReadyLegacyJob(LightweightJobRecord job) {
        return "GLANDAR".equalsIgnoreCase(job.engineProvider())
            && "READY".equalsIgnoreCase(job.status())
            && Boolean.TRUE.equals(job.viewerAvailable());
    }

    private String sourceExtension(String originalName) {
        if (originalName == null || originalName.isBlank()) {
            return "UNKNOWN";
        }
        String fileName = originalName.replace('\\', '/');
        int slash = fileName.lastIndexOf('/');
        int dot = fileName.lastIndexOf('.');
        if (dot <= slash || dot == fileName.length() - 1) {
            return "UNKNOWN";
        }
        return fileName.substring(dot + 1).toUpperCase(Locale.ROOT);
    }
}
