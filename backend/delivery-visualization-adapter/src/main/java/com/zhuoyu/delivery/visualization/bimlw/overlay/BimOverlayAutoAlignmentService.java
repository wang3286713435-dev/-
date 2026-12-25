package com.zhuoyu.delivery.visualization.bimlw.overlay;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.AlignmentDiagnostic;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.MemberAlignmentTransform;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * Deterministic 3-tier automatic alignment solver for multi-discipline IFC overlays:
 * L1: Shared SDK coordination frame within building scale (<= 500m, vertical <= 50m).
 * L2: Source IFC IfcBuilding placement matrix translation recovery (Z-up -> Y-up).
 * L3: Safe fallback returning NEEDS_MANUAL_ALIGNMENT with diagnostic & bring-near vector.
 */
@Service
public class BimOverlayAutoAlignmentService {

    static final double MAX_SHARED_HORIZ_DISTANCE_METERS = 500.0d;
    static final double MAX_SHARED_VERT_GAP_METERS = 50.0d;
    static final double ROTATION_EPSILON = 1e-5d;

    public AlignmentDecision solve(JsonNode referenceMetadata, JsonNode memberMetadata) {
        if (referenceMetadata == null || memberMetadata == null) {
            return needsManual(
                "METADATA_MISSING",
                "缺少部分坐标元数据，已允许直接打开，请检查位置并在需要时手动对齐。",
                null,
                null,
                new double[]{0d, 0d, 0d}
            );
        }

        double[] refCenter = boundsCenter(referenceMetadata);
        double[] memCenter = boundsCenter(memberMetadata);
        double[] bringNear = (refCenter != null && memCenter != null)
            ? new double[]{refCenter[0] - memCenter[0], refCenter[1] - memCenter[1], refCenter[2] - memCenter[2]}
            : new double[]{0d, 0d, 0d};
        Double storeyDelta = storeyElevationDelta(referenceMetadata, memberMetadata);
        Double distance = (refCenter != null && memCenter != null)
            ? Math.hypot(Math.hypot(bringNear[0], bringNear[1]), bringNear[2])
            : null;
        double vertGap = (refCenter != null && memCenter != null) ? Math.abs(bringNear[1]) : 0d;

        JsonNode refCoordRef = referenceMetadata.path("coordinateReference");
        JsonNode memCoordRef = memberMetadata.path("coordinateReference");

        // Check geometry unit compatibility when both explicitly report unitMetersPerUnit.
        if (refCoordRef.hasNonNull("unitMetersPerUnit") && memCoordRef.hasNonNull("unitMetersPerUnit")) {
            double refUnit = refCoordRef.get("unitMetersPerUnit").asDouble(1.0d);
            double memUnit = memCoordRef.get("unitMetersPerUnit").asDouble(1.0d);
            if (Double.isFinite(refUnit) && Double.isFinite(memUnit) && refUnit > 0d && memUnit > 0d) {
                // Note: IfcImporter normalizes .frag to meters; warn only if units differ AND distance is huge.
                boolean unitDiffers = Math.abs(refUnit - memUnit) > 1e-9d;
                if (unitDiffers && distance != null && distance > MAX_SHARED_HORIZ_DISTANCE_METERS) {
                    return needsManual(
                        "UNIT_OR_ORIGIN_MISMATCH",
                        String.format(Locale.ROOT,
                            "源模型单位不同且空间中心相差约 %.1f m，请先一键拉近后手动对齐。", distance),
                        distance,
                        storeyDelta,
                        bringNear
                    );
                }
            }
        }

        // Check SDK coordination matrix rotation consistency when present.
        double[] refMat = readMatrix16(refCoordRef.path("fragmentCoordinationMatrix"));
        double[] memMat = readMatrix16(memCoordRef.path("fragmentCoordinationMatrix"));
        boolean rotationCompatible = true;
        if (refMat != null && memMat != null) {
            int[] linear = {0, 1, 2, 4, 5, 6, 8, 9, 10};
            for (int idx : linear) {
                if (Math.abs(refMat[idx] - memMat[idx]) > ROTATION_EPSILON) {
                    rotationCompatible = false;
                    break;
                }
            }
        }

        // L2: Explicit IfcBuilding placement translation recovery when available.
        BuildingMatch buildingMatch = matchBuildingTranslation(refCoordRef, memCoordRef);
        if (buildingMatch != null && rotationCompatible) {
            double[] offset = buildingMatch.viewerTranslation();
            if (Math.hypot(Math.hypot(offset[0], offset[1]), offset[2]) > 1e-4d) {
                double[] shiftedCenter = memCenter == null ? null : new double[]{
                    memCenter[0] + offset[0],
                    memCenter[1] + offset[1],
                    memCenter[2] + offset[2]
                };
                double shiftedDist = (refCenter != null && shiftedCenter != null)
                    ? Math.hypot(
                        Math.hypot(refCenter[0] - shiftedCenter[0], refCenter[1] - shiftedCenter[1]),
                        refCenter[2] - shiftedCenter[2]
                    )
                    : 0d;
                if (shiftedDist <= MAX_SHARED_HORIZ_DISTANCE_METERS) {
                    return new AlignmentDecision(
                        OverlayDtos.MODE_AUTO_BUILDING_FRAME,
                        new MemberAlignmentTransform(offset[0], offset[1], offset[2], 0d,
                            new double[]{0d, 0d, 0d}, "AUTO_BUILDING_FRAME", null, null),
                        new AlignmentDiagnostic(
                            OverlayDtos.MODE_AUTO_BUILDING_FRAME,
                            "BUILDING_FRAME_RESTORED",
                            String.format(Locale.ROOT,
                                "已按源 IFC 建筑基点自动补偿平移 [%.2f, %.2f, %.2f] m。",
                                offset[0], offset[1], offset[2]),
                            shiftedDist,
                            storeyDelta,
                            new double[]{0d, 0d, 0d}
                        )
                    );
                }
            }
        }

        if (!rotationCompatible) {
            return needsManual(
                "ROTATION_MISMATCH",
                "检测到两专业模型坐标旋转角不一致，请进入「手动对齐」使用 2 点对齐。",
                distance,
                storeyDelta,
                bringNear
            );
        }

        // L1: Shared coordinates within reasonable building scale.
        if (distance != null && distance <= MAX_SHARED_HORIZ_DISTANCE_METERS && vertGap <= MAX_SHARED_VERT_GAP_METERS) {
            return new AlignmentDecision(
                OverlayDtos.MODE_AUTO_SHARED_COORDS,
                MemberAlignmentTransform.identity("AUTO_SHARED_COORDS"),
                new AlignmentDiagnostic(
                    OverlayDtos.MODE_AUTO_SHARED_COORDS,
                    "SHARED_COORDS_OK",
                    "已按源共享坐标自动叠合。",
                    distance,
                    storeyDelta,
                    new double[]{0d, 0d, 0d}
                )
            );
        }

        String msg;
        if (distance != null && distance > MAX_SHARED_HORIZ_DISTANCE_METERS) {
            msg = String.format(Locale.ROOT,
                "检测到两模型空间中心相差约 %.1f m（可能为世界坐标与本地原点混用），请进入「手动对齐」一键拉近后贴合。",
                distance);
        } else if (vertGap > MAX_SHARED_VERT_GAP_METERS) {
            msg = String.format(Locale.ROOT,
                "检测到两模型标高相差约 %.1f m，请进入「手动对齐」按楼层标高贴合。",
                vertGap);
        } else {
            msg = "无法自动确认共享坐标，请打开模型核对并在需要时手动对齐。";
        }
        return needsManual(
            distance != null && distance > MAX_SHARED_HORIZ_DISTANCE_METERS ? "ORIGIN_OFFSET_TOO_LARGE" : "VERTICAL_OFFSET_TOO_LARGE",
            msg,
            distance,
            storeyDelta,
            bringNear
        );
    }

    private static AlignmentDecision needsManual(
        String reasonCode,
        String message,
        Double distance,
        Double storeyDelta,
        double[] bringNear
    ) {
        return new AlignmentDecision(
            OverlayDtos.MODE_NEEDS_MANUAL_ALIGNMENT,
            MemberAlignmentTransform.identity("NEEDS_MANUAL_ALIGNMENT"),
            new AlignmentDiagnostic(
                OverlayDtos.MODE_NEEDS_MANUAL_ALIGNMENT,
                reasonCode,
                message,
                distance,
                storeyDelta,
                bringNear
            )
        );
    }

    private static BuildingMatch matchBuildingTranslation(JsonNode refCoordRef, JsonNode memCoordRef) {
        JsonNode refBuildings = refCoordRef.path("buildings");
        JsonNode memBuildings = memCoordRef.path("buildings");
        if (!refBuildings.isArray() || !memBuildings.isArray() || refBuildings.isEmpty() || memBuildings.isEmpty()) {
            return null;
        }
        for (JsonNode refB : refBuildings) {
            double[] rMat = readMatrix16(refB.path("matrixMeters"));
            if (rMat == null || !isTranslationOnly(rMat)) {
                continue;
            }
            String refGuid = refB.path("globalId").asText(null);
            String refName = normalizeName(refB.path("name").asText(null));
            for (JsonNode memB : memBuildings) {
                double[] mMat = readMatrix16(memB.path("matrixMeters"));
                if (mMat == null || !isTranslationOnly(mMat)) {
                    continue;
                }
                String memGuid = memB.path("globalId").asText(null);
                String memName = normalizeName(memB.path("name").asText(null));
                boolean matched = (refGuid != null && refGuid.equals(memGuid))
                    || (refName != null && refName.equals(memName))
                    || (refBuildings.size() == 1 && memBuildings.size() == 1);
                if (matched) {
                    // Matches viewer-building-frame.mjs: IFC Z-up -> Viewer Y-up
                    double dx = rMat[3] - mMat[3];
                    double dy = rMat[11] - mMat[11];
                    double dz = mMat[7] - rMat[7];
                    return new BuildingMatch(new double[]{
                        dx == 0d ? 0d : dx,
                        dy == 0d ? 0d : dy,
                        dz == 0d ? 0d : dz
                    });
                }
            }
        }
        return null;
    }

    private static boolean isTranslationOnly(double[] m) {
        for (int i = 0; i < 16; i++) {
            if (i == 3 || i == 7 || i == 11) {
                if (!Double.isFinite(m[i]) || Math.abs(m[i]) > 1e6d) {
                    return false;
                }
            } else {
                double expected = (i == 0 || i == 5 || i == 10 || i == 15) ? 1.0d : 0.0d;
                if (!Double.isFinite(m[i]) || Math.abs(m[i] - expected) > 1e-6d) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Double storeyElevationDelta(JsonNode refMeta, JsonNode memMeta) {
        JsonNode refStoreys = refMeta.path("coordinateReference").path("storeys");
        JsonNode memStoreys = memMeta.path("coordinateReference").path("storeys");
        if (!refStoreys.isArray() || !memStoreys.isArray() || refStoreys.isEmpty() || memStoreys.isEmpty()) {
            return null;
        }
        for (JsonNode rs : refStoreys) {
            if (!rs.hasNonNull("elevationMeters")) {
                continue;
            }
            String rn = normalizeName(rs.path("name").asText(null));
            if (rn == null) {
                continue;
            }
            for (JsonNode ms : memStoreys) {
                if (!ms.hasNonNull("elevationMeters")) {
                    continue;
                }
                if (rn.equals(normalizeName(ms.path("name").asText(null)))) {
                    return rs.get("elevationMeters").asDouble() - ms.get("elevationMeters").asDouble();
                }
            }
        }
        if (refStoreys.size() == 1 && memStoreys.size() == 1
            && refStoreys.get(0).hasNonNull("elevationMeters")
            && memStoreys.get(0).hasNonNull("elevationMeters")) {
            return refStoreys.get(0).get("elevationMeters").asDouble()
                - memStoreys.get(0).get("elevationMeters").asDouble();
        }
        return null;
    }

    private static double[] boundsCenter(JsonNode metadata) {
        JsonNode min = metadata.path("bounds").path("minimum");
        JsonNode max = metadata.path("bounds").path("maximum");
        if (!min.isArray() || !max.isArray() || min.size() != 3 || max.size() != 3) {
            return null;
        }
        double[] center = new double[3];
        for (int i = 0; i < 3; i++) {
            double lo = min.get(i).asDouble(Double.NaN);
            double hi = max.get(i).asDouble(Double.NaN);
            if (!Double.isFinite(lo) || !Double.isFinite(hi)) {
                return null;
            }
            center[i] = (lo + hi) * 0.5d;
        }
        return center;
    }

    private static double[] readMatrix16(JsonNode node) {
        if (node == null || !node.isArray() || node.size() != 16) {
            return null;
        }
        double[] m = new double[16];
        for (int i = 0; i < 16; i++) {
            double v = node.get(i).asDouble(Double.NaN);
            if (!Double.isFinite(v)) {
                return null;
            }
            m[i] = v;
        }
        return m;
    }

    private static String normalizeName(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private record BuildingMatch(double[] viewerTranslation) {
    }

    public record AlignmentDecision(
        String alignmentMode,
        MemberAlignmentTransform autoTransform,
        AlignmentDiagnostic diagnostic
    ) {
    }
}
