package com.zhuoyu.delivery.visualization.orchestration;

import com.zhuoyu.delivery.visualization.engine.GlandarEngineSettings;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ProviderCapabilityRegistry {

    private final GlandarEngineSettings glandarEngineSettings;

    public ProviderCapabilityRegistry(GlandarEngineSettings glandarEngineSettings) {
        this.glandarEngineSettings = glandarEngineSettings;
    }

    public List<ProviderCapability> capabilities() {
        return List.of(
            new ProviderCapability(
                PreviewProviderId.NATIVE_GLTF,
                PreviewProviderRole.NATIVE,
                ProviderImplementationState.AVAILABLE,
                List.of("GLB", "GLTF"),
                List.of(PreviewProfile.QUICK_3D),
                true,
                "已对象化 GLB / 自包含 GLTF 的原生 QUICK_3D 预览路线。"
            ),
            new ProviderCapability(
                PreviewProviderId.OPEN_IFC,
                PreviewProviderRole.PRIMARY,
                ProviderImplementationState.PLANNED,
                List.of("IFC"),
                List.of(PreviewProfile.QUICK_3D, PreviewProfile.IFC_BIM),
                true,
                "IFC 几何、构件和属性的开源主路线，LW2 再实现。"
            ),
            new ProviderCapability(
                PreviewProviderId.BLENDER,
                PreviewProviderRole.AUXILIARY,
                ProviderImplementationState.PLANNED,
                List.of("GLB", "GLTF", "OBJ", "FBX", "STL"),
                List.of(PreviewProfile.THUMBNAIL, PreviewProfile.QUICK_3D),
                true,
                "缩略图和低精度几何预览辅助路线，不提供构件级 BIM 承诺。"
            ),
            new ProviderCapability(
                PreviewProviderId.REVIT_BRIDGE,
                PreviewProviderRole.BRIDGE,
                ProviderImplementationState.PLANNED,
                List.of("RVT"),
                List.of(PreviewProfile.IFC_BIM),
                true,
                "将 RVT 受控导出为 IFC 中间产物的桥接路线，LW3 再实现。"
            ),
            new ProviderCapability(
                PreviewProviderId.GLANDAR_LEGACY,
                PreviewProviderRole.LEGACY,
                legacyState(),
                List.of("RVT", "IFC", "NWD", "NWC"),
                List.of(PreviewProfile.LEGACY_BIM),
                false,
                "仅兼容历史葛兰岱尔轻量化结果和过渡任务，不作为新任务默认路线。"
            )
        );
    }

    public ProviderImplementationState legacyState() {
        return glandarEngineSettings.readyForHandshake()
            ? ProviderImplementationState.LEGACY_CONFIGURED
            : ProviderImplementationState.LEGACY_NOT_CONFIGURED;
    }
}
