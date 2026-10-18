package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Immutable image digest plus the build identity baked into that image. */
public record BimLwRestrictedWorkerIdentity(
    String imageReference,
    String imageDigest,
    String bakedWorkerBuildId
) {
    private static final Pattern IMAGE = Pattern.compile(
        "^[a-z0-9][a-z0-9./:_-]*@sha256:([a-f0-9]{64})$"
    );
    private static final Pattern IMAGE_DIGEST = Pattern.compile(
        "^sha256:[a-f0-9]{64}$"
    );

    public BimLwRestrictedWorkerIdentity {
        imageReference = Objects.requireNonNull(
            imageReference,
            "imageReference"
        );
        imageDigest = Objects.requireNonNull(imageDigest, "imageDigest");
        bakedWorkerBuildId = Objects.requireNonNull(
            bakedWorkerBuildId,
            "bakedWorkerBuildId"
        );
        Matcher image = IMAGE.matcher(imageReference);
        if (
            !image.matches()
                || !IMAGE_DIGEST.matcher(imageDigest).matches()
                || !imageDigest.equals("sha256:" + image.group(1))
                || unsafe(imageReference)
                || unsafe(bakedWorkerBuildId)
        ) {
            throw new IllegalArgumentException(
                "worker identity must be immutable"
            );
        }
    }

    private static boolean unsafe(String value) {
        return value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0;
    }
}
