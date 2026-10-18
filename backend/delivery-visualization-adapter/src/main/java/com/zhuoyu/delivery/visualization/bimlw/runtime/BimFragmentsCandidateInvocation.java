package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.file.Path;
import java.util.Objects;
import java.util.regex.Pattern;

/** One storage-neutral Fragments candidate request over local immutable inputs. */
public record BimFragmentsCandidateInvocation(
    Path attemptRoot,
    Path sourcePath,
    Path evidenceDirectory,
    Path outputRoot,
    Path candidateDirectory,
    String modelId,
    String ifcImageDigest,
    BimLwV2ContainerExecutionScope executionScope
) {

    private static final Pattern IMAGE_DIGEST = Pattern.compile(
        "^sha256:[a-f0-9]{64}$"
    );

    public BimFragmentsCandidateInvocation {
        attemptRoot = Objects.requireNonNull(attemptRoot, "attemptRoot");
        sourcePath = Objects.requireNonNull(sourcePath, "sourcePath");
        evidenceDirectory = Objects.requireNonNull(
            evidenceDirectory,
            "evidenceDirectory"
        );
        outputRoot = Objects.requireNonNull(outputRoot, "outputRoot");
        candidateDirectory = Objects.requireNonNull(
            candidateDirectory,
            "candidateDirectory"
        );
        modelId = Objects.requireNonNull(modelId, "modelId");
        ifcImageDigest = Objects.requireNonNull(
            ifcImageDigest,
            "ifcImageDigest"
        );
        executionScope = Objects.requireNonNull(
            executionScope,
            "executionScope"
        );
        if (!IMAGE_DIGEST.matcher(ifcImageDigest).matches()) {
            throw new IllegalArgumentException(
                "ifcImageDigest must be an immutable SHA-256 digest"
            );
        }
    }
}
