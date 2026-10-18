package com.zhuoyu.delivery.visualization.bimlw.domain;

import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import java.util.Objects;
import java.util.regex.Pattern;

public record BimJobIdentity(
    long projectId,
    long modelId,
    long revisionId,
    String renderConfigVersion,
    BimProfile profile
) {

    private static final Pattern CONFIG_VERSION =
        Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");

    public BimJobIdentity {
        if (projectId <= 0) {
            throw new IllegalArgumentException("projectId must be positive");
        }
        if (modelId <= 0) {
            throw new IllegalArgumentException("modelId must be positive");
        }
        if (revisionId <= 0) {
            throw new IllegalArgumentException("revisionId must be positive");
        }
        if (renderConfigVersion == null || renderConfigVersion.isBlank()) {
            throw new IllegalArgumentException("renderConfigVersion must not be blank");
        }
        renderConfigVersion = renderConfigVersion.trim();
        if (!CONFIG_VERSION.matcher(renderConfigVersion).matches()) {
            throw new IllegalArgumentException("renderConfigVersion has an invalid format");
        }
        profile = Objects.requireNonNull(profile, "profile");
    }
}
