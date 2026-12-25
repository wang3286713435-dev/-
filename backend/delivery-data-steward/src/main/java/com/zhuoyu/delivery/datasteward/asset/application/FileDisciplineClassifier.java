package com.zhuoyu.delivery.datasteward.asset.application;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Best-effort engineering discipline & storey label inference from directory names
 * and file names. Always maps to built-in codes in {@code data_asset_disciplines}.
 */
public final class FileDisciplineClassifier {

    private static final Pattern STRUCTURE_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(?:S|STR|STRUCT|STRUCTURE|ST|TJ)(?:$|[^A-Za-z0-9])|结构|土建"
    );
    private static final Pattern ARCHITECTURE_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(?:A|AR|ARCH|ARCHITECTURE|JZ)(?:$|[^A-Za-z0-9])|建筑"
    );
    private static final Pattern HVAC_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(?:HVAC|NT|AC|VENT)(?:$|[^A-Za-z0-9])|暖通|通风|空调"
    );
    private static final Pattern PLUMBING_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(?:PL|PLUMB|PLUMBING|PS|WS|DR|GPS)(?:$|[^A-Za-z0-9])|给排水|给水|排水|水暖"
    );
    private static final Pattern ELECTRICAL_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(?:E|EL|ELE|ELEC|ELECTRICAL|DQ|QD|RD)(?:$|[^A-Za-z0-9])|电气|强电|弱电|变配电|照明"
    );
    private static final Pattern FIRE_PROTECTION_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(?:FP|FIRE|XF)(?:$|[^A-Za-z0-9])|消防|喷淋|防排烟"
    );
    private static final Pattern INTELLIGENT_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(?:INT|INTELLIGENT|BMS|BAS|ELV|ZNH)(?:$|[^A-Za-z0-9])|智能化|楼控|安防|自控"
    );
    private static final Pattern GENERAL_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(?:MEP|JD|GEN|GENERAL|COMB|AXIS|ZH)(?:$|[^A-Za-z0-9])|机电|综合|合模|\\d+[\\s\\-~]+\\d+轴"
    );
    private static final Pattern STOREY_PATTERN = Pattern.compile(
        "(?:^|[^A-Za-z0-9])(B[1-9]\\d?|F[1-9]\\d?|[1-9]\\d?F|L[1-9]\\d?|RF|ROOF|地下[一二三四五六七八九十\\d]+层|[一二三四五六七八九十\\d]+层|首层|屋顶)(?:$|[^A-Za-z0-9])",
        Pattern.CASE_INSENSITIVE
    );

    private FileDisciplineClassifier() {
    }

    /**
     * Precedence: explicitCode > directoryDefault > infer(directoryName) > infer(fileName).
     */
    public static Optional<String> resolve(
        String explicitCode,
        String directoryDefaultCode,
        String directoryName,
        String fileName
    ) {
        String normalizedExplicit = normalizeCode(explicitCode);
        if (normalizedExplicit != null) {
            return Optional.of(normalizedExplicit);
        }
        String normalizedDirDefault = normalizeCode(directoryDefaultCode);
        if (normalizedDirDefault != null) {
            return Optional.of(normalizedDirDefault);
        }
        Optional<String> fromDir = inferFromText(directoryName);
        if (fromDir.isPresent()) {
            return fromDir;
        }
        return inferFromText(fileName);
    }

    public static Optional<String> inferFromText(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        // Strip file extension and trailing numeric revision suffixes like "(6)" or "_v2".
        String cleaned = raw.trim()
            .replaceFirst("(?i)\\.(ifc|rvt|nwd|nwc|dwg|dxf|pdf|obj|glb|gltf)$", "")
            .replaceAll("\\(\\d+\\)", "")
            .replace('_', ' ')
            .replace('-', ' ')
            .toUpperCase(Locale.ROOT);
        if (FIRE_PROTECTION_PATTERN.matcher(cleaned).find()) {
            return Optional.of("FIRE_PROTECTION");
        }
        if (HVAC_PATTERN.matcher(cleaned).find()) {
            return Optional.of("HVAC");
        }
        if (PLUMBING_PATTERN.matcher(cleaned).find()) {
            return Optional.of("PLUMBING");
        }
        if (ELECTRICAL_PATTERN.matcher(cleaned).find()) {
            return Optional.of("ELECTRICAL");
        }
        if (INTELLIGENT_PATTERN.matcher(cleaned).find()) {
            return Optional.of("INTELLIGENT");
        }
        if (GENERAL_PATTERN.matcher(cleaned).find()) {
            return Optional.of("GENERAL");
        }
        if (STRUCTURE_PATTERN.matcher(cleaned).find()) {
            return Optional.of("STRUCTURE");
        }
        if (ARCHITECTURE_PATTERN.matcher(cleaned).find()) {
            return Optional.of("ARCHITECTURE");
        }
        return Optional.empty();
    }

    public static Optional<String> inferStoreyLabel(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        var matcher = STOREY_PATTERN.matcher(raw.trim());
        if (matcher.find()) {
            return Optional.of(matcher.group(1).toUpperCase(Locale.ROOT));
        }
        return Optional.empty();
    }

    private static String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }
}
