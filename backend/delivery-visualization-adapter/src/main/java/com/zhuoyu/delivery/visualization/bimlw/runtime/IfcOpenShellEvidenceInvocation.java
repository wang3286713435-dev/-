package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.file.Path;
import java.util.Objects;

/** One private, storage-neutral IFC source and one new evidence directory. */
public record IfcOpenShellEvidenceInvocation(
    Path attemptRoot,
    Path sourcePath,
    Path outputRoot,
    Path evidenceDirectory,
    BimLwV2ContainerExecutionScope executionScope
) {
    public IfcOpenShellEvidenceInvocation {
        attemptRoot = Objects.requireNonNull(attemptRoot, "attemptRoot");
        sourcePath = Objects.requireNonNull(sourcePath, "sourcePath");
        outputRoot = Objects.requireNonNull(outputRoot, "outputRoot");
        evidenceDirectory = Objects.requireNonNull(
            evidenceDirectory,
            "evidenceDirectory"
        );
        executionScope = Objects.requireNonNull(
            executionScope,
            "executionScope"
        );
    }
}
